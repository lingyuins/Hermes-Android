package com.xiaoxing.app.hermes

import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A non-2xx dashboard response. Only the status code is exposed; the body is discarded. */
class DashboardHttpException(val statusCode: Int) : IOException("HTTP $statusCode")

/** A JSON-RPC error. The gateway's free-form error message is never surfaced. */
class DashboardRpcException(val code: Int) : IOException("RPC failed ($code)")

/** A JSON-RPC call did not receive its correlated result in time. */
class DashboardTimeoutException : IOException("RPC timed out")

/** The dashboard socket is not connected, or it changed while an operation was running. */
class DashboardDisconnectedException : IOException("Dashboard is not connected")

/** The client was closed while the operation was in flight. */
class DashboardClosedException : IOException("DashboardClient is closed")

/** A response did not match the dashboard protocol. No response content is retained. */
class DashboardProtocolException : IOException("Invalid dashboard response")

/** The dashboard transport failed. [httpCode] is 0 when no HTTP status was observed. */
class DashboardConnectionException(val httpCode: Int = 0) :
    IOException(if (httpCode > 0) "WebSocket HTTP $httpCode" else "Dashboard connection failed")

/**
 * Blocking REST + JSON-RPC 2.0 WebSocket client for the Hermes dashboard.
 *
 * The dashboard contract (verified against hermes-mobile and hermes-agent):
 *  - basic login is `POST {prefix}/auth/password-login`;
 *  - a gated session mints a single-use ticket at `POST {prefix}/api/auth/ws-ticket`;
 *  - the socket lives at `{prefix}/api/ws`, with `?ticket=` for a gated session or `?token=`
 *    for a loopback dashboard token;
 *  - after `gateway.ready` the client advertises `client.capabilities {server_requests:true}`;
 *  - gateway-originated JSON-RPC requests are delivered to [onEvent] as `server.request` and are
 *    answered only through [respond] (never automatically replayed).
 *
 * Security boundaries:
 *  - [HermesApi.normalizedBase] policy is reused: HTTPS, or plain HTTP only for a literal
 *    loopback host; credentials/queries/fragments in the base URL are rejected;
 *  - paths preserve the base URL prefix and may not change the origin;
 *  - redirects are never followed and a cross-origin socket/response is rejected;
 *  - auth cookies are host/path/secure matched and persisted only through [onCredentials] as an
 *    explicit JSON string of dashboard session cookies (never the password);
 *  - errors expose status/JSON-RPC codes only, never response bodies, tokens, tickets or URLs.
 */
class DashboardClient(
    baseUrl: String,
    token: String = "",
    cookies: String = "",
    profile: String = "default",
    private val onCredentials: (String) -> Unit = {},
) : Closeable {

    /** Canonical gateway base URL, prefix preserved and trailing slash removed. */
    val baseUrl: String = HermesApi.normalizedBase(baseUrl)

    private val baseHttpUrl: HttpUrl = this.baseUrl.toHttpUrl()
    private val token: String = normalizeToken(token)
    private val profile: String = normalizeProfile(profile)

    @Volatile
    private var closed = false

    private val cookieJar = SessionCookieJar(cookies) { value ->
        if (!closed) onCredentials(value)
    }
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(cookieJar)
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(REQUEST_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .pingInterval(PING_INTERVAL_MS.toLong(), TimeUnit.MILLISECONDS)
        .build()

    private val stateLock = Any()
    private val connectLock = Any()
    private val generation = AtomicInteger(0)
    private val requestIds = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, PendingCall>()
    private val serverRequestGenerations = ConcurrentHashMap<String, Int>()
    private val inFlightCalls = ConcurrentHashMap.newKeySet<Call>()
    private val callbacks: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "dashboard-events").apply { isDaemon = true }
    }

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var connected = false

    @Volatile
    private var ready = false

    @Volatile
    private var eventCallback: ((String, JSONObject) -> Unit)? = null

    // Only the connect() thread and the current socket listener touch this waiter.
    private var readyWaiter: CompletableFuture<JSONObject>? = null

    /** True after the socket handshake completes; false after close or disconnect. */
    val isConnected: Boolean get() = connected

    /**
     * Execute one JSON HTTP request and return a JSON object.
     *
     * The top-level array fallback is `{"items": ...}`, matching [HermesApi.request]. The base URL
     * path prefix is preserved. `profile` is appended only for the dashboard's profile-scoped
     * management routes and only when the caller did not supply a profile already.
     */
    fun request(method: String, path: String, body: JSONObject? = null): JSONObject =
        execute(normalizeMethod(method), path, body, sendBearer = true)

    /**
     * Sign in with the dashboard's basic provider.
     *
     * Sends the exact upstream body `{provider, username, password, next}` to
     * `{prefix}/auth/password-login` without following redirects. Only dashboard session cookies
     * survive; [onCredentials] receives their explicit JSON representation. The password itself
     * is never stored or returned.
     */
    fun passwordLogin(username: String, password: String) {
        require(username.isNotBlank()) { "Username must not be blank" }
        require(password.isNotEmpty()) { "Password must not be empty" }
        val payload = JSONObject()
            .put("provider", "basic")
            .put("username", username)
            .put("password", password)
            .put("next", "")
        execute(
            "POST",
            LOGIN_PATH,
            payload,
            sendBearer = false,
            decorateProfile = false,
            parseResponse = false,
        )
    }

    /**
     * Connect the dashboard WebSocket and block until the real `gateway.ready` arrives, then send
     * and await `client.capabilities {server_requests:true}` (an old gateway's `-32601` is
     * tolerated).
     *
     * [onEvent] receives notifications as their real `params.type` plus the complete `params`
     * envelope (`{type, session_id, seq, payload, ...}`) so identity and sequence fencing stay
     * intact. Gateway-originated JSON-RPC requests are delivered as `"server.request"` with the
     * complete frame, including its `id`.
     * An unexpected disconnect is reported once as `"connection.closed"` with only the code.
     */
    fun connect(onEvent: (String, JSONObject) -> Unit) {
        synchronized(connectLock) {
            ensureOpen()
            eventCallback = onEvent
            synchronized(stateLock) {
                if (connected && ready) return
            }

            val gen = beginConnection()
            val waiter = CompletableFuture<JSONObject>()
            synchronized(stateLock) {
                if (closed || generation.get() != gen) {
                    throw DashboardClosedException()
                }
                readyWaiter = waiter
            }

            try {
                val credential = credentialFor(gen)
                val request = buildSocketRequest(credential)
                ensureCurrent(gen)
                val newSocket = client.newWebSocket(request, SocketListener(gen))
                synchronized(stateLock) {
                    if (closed || generation.get() != gen) {
                        newSocket.cancel()
                        throw DashboardClosedException()
                    }
                    socket = newSocket
                }

                try {
                    waiter.get(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                } catch (timeout: TimeoutException) {
                    abortConnection(gen, DashboardConnectionException())
                    throw DashboardConnectionException()
                } catch (error: ExecutionException) {
                    throw connectionFailure(error.cause)
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    abortConnection(gen, DashboardDisconnectedException())
                    throw DashboardDisconnectedException()
                }

                negotiateCapabilities(gen)
            } catch (error: Exception) {
                if (error is DashboardClosedException) throw error
                val safeError = if (error is IOException) error else DashboardConnectionException()
                abortConnection(gen, safeError)
                if (error is DashboardHttpException || error is DashboardProtocolException ||
                    error is DashboardConnectionException || error is DashboardDisconnectedException
                ) {
                    throw error
                }
                throw connectionFailure(error)
            }
        }
    }

    /**
     * Send one JSON-RPC request on the current socket and block for its correlated result.
     *
     * Requests are correlated by id, so out-of-order responses resolve the right caller.
     * A disconnect fails every pending call; this client never queues or replays a request.
     */
    fun rpc(method: String, params: JSONObject = JSONObject()): JSONObject {
        ensureOpen()
        val name = normalizeRpcMethod(method)
        val requestParams = decorateParams(name, params)
        val gen: Int
        synchronized(stateLock) {
            if (!connected || !ready) throw DashboardDisconnectedException()
            gen = generation.get()
        }
        val call = startRequest(name, requestParams, gen)
        try {
            return call.future.get(RPC_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            pending.remove(call.id)
            throw DashboardTimeoutException()
        } catch (error: ExecutionException) {
            throw rpcFailure(error.cause)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            pending.remove(call.id)
            throw DashboardDisconnectedException()
        }
    }

    /**
     * Answer a gateway-originated JSON-RPC request with its exact id. The frame is a result
     * response (no `method`); it is sent only on the socket generation that delivered the request.
     */
    fun respond(id: String, result: JSONObject): Boolean {
        require(id.isNotBlank()) { "Request id must not be blank" }
        val owner = claimServerRequest(id) ?: return false
        val frame = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("result", result)
        val sent = sendFrame(frame, owner)
        if (sent) serverRequestGenerations.remove(id, owner)
        return sent
    }

    /** Answer a gateway-originated request with a standard JSON-RPC error. */
    private fun respondError(id: String, code: Int, message: String): Boolean {
        require(id.isNotBlank()) { "Request id must not be blank" }
        val owner = claimServerRequest(id) ?: return false
        val safeMessage = message.filter { it >= ' ' && it != '\u007f' }.take(256)
        val frame = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put(
                "error",
                JSONObject()
                    .put("code", code)
                    .put("message", safeMessage),
            )
        val sent = sendFrame(frame, owner)
        if (sent) serverRequestGenerations.remove(id, owner)
        return sent
    }

    /**
     * Cancel in-flight HTTP calls, the WebSocket, and every pending RPC. Pending futures fail with
     * [DashboardClosedException]. An intentional close never emits `connection.closed`.
     */
    override fun close() {
        var ws: WebSocket? = null
        var waiter: CompletableFuture<JSONObject>? = null
        synchronized(stateLock) {
            if (closed) return
            closed = true
            generation.incrementAndGet()
            connected = false
            ready = false
            ws = socket
            socket = null
            waiter = readyWaiter
            readyWaiter = null
        }
        runCatching { ws?.cancel() }
        failPending(DashboardClosedException())
        serverRequestGenerations.clear()
        for (call in inFlightCalls) {
            runCatching { call.cancel() }
        }
        inFlightCalls.clear()
        waiter?.completeExceptionally(DashboardClosedException())
        runCatching { client.connectionPool.evictAll() }
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { callbacks.shutdownNow() }
    }

    // ── REST ─────────────────────────────────────────────────────────────

    private fun execute(
        method: String,
        path: String,
        body: JSONObject?,
        sendBearer: Boolean,
        decorateProfile: Boolean = true,
        parseResponse: Boolean = true,
    ): JSONObject {
        ensureOpen()
        val normalizedPath = normalizeRequestPath(path)
        val effectivePath = if (decorateProfile) decoratePath(normalizedPath) else normalizedPath
        val url = buildUrl(effectivePath)
        val bodyBytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        if (bodyBytes != null) {
            require(bodyBytes.size <= MAX_BODY_BYTES) { "Request body exceeds size limit" }
        }
        val builder = Request.Builder()
            .url(url)
            .header("Accept", ACCEPT_JSON)
        if (sendBearer && token.isNotEmpty()) {
            builder.header("Authorization", "Bearer $token")
        }
        when {
            bodyBytes != null -> builder.method(method, bodyBytes.toRequestBody(JSON_MEDIA_TYPE))
            method == "GET" || method == "DELETE" -> builder.method(method, null)
            else -> builder.method(method, EMPTY_BODY)
        }
        val call = client.newCall(builder.build())
        inFlightCalls.add(call)
        if (closed) {
            inFlightCalls.remove(call)
            call.cancel()
            throw DashboardClosedException()
        }
        try {
            call.execute().use { response ->
                ensureSameOrigin(response)
                if (!response.isSuccessful) throw DashboardHttpException(response.code)
                if (!parseResponse) return JSONObject()
                val input = response.body?.byteStream()
                val payload = if (input == null) "" else input.use { readBounded(it, MAX_BODY_BYTES) }
                if (payload.isNotBlank() && !isJsonResponse(response)) {
                    throw DashboardProtocolException()
                }
                return parseObject(payload)
            }
        } catch (error: IOException) {
            if (closed) throw DashboardClosedException()
            if (error is DashboardHttpException || error is DashboardProtocolException ||
                error is DashboardClosedException
            ) {
                throw error
            }
            // Raw OkHttp transport messages can include the URL/query; expose a safe generic error.
            throw DashboardConnectionException()
        } finally {
            inFlightCalls.remove(call)
        }
    }

    /** A missing content type is tolerated for older gateways; a declared non-JSON type is not. */
    private fun isJsonResponse(response: Response): Boolean {
        val raw = response.header("Content-Type") ?: return true
        val type = raw.substringBefore(';').trim().lowercase()
        return type == "application/json" || type.endsWith("+json")
    }

    private fun ensureSameOrigin(response: Response) {
        val url = response.request.url
        if (url.scheme != baseHttpUrl.scheme ||
            url.host != baseHttpUrl.host ||
            url.port != baseHttpUrl.port
        ) {
            throw DashboardProtocolException()
        }
    }

    private fun normalizeRequestPath(path: String): String {
        val value = path.trim()
        require(value.isNotEmpty()) { "path must not be blank" }
        require(!value.contains("://", ignoreCase = true)) { "path must not be an absolute URL" }
        require(!value.startsWith("//")) { "path must not be protocol-relative" }
        return if (value.startsWith("/")) value else "/$value"
    }

    private fun buildUrl(path: String): HttpUrl {
        require(path.startsWith("/")) { "path must begin with '/'" }
        require(!path.startsWith("//")) { "path must not be protocol-relative" }
        require(path.none { it == '\r' || it == '\n' || it == '\u0000' }) {
            "path contains control characters"
        }
        require(!path.contains('#')) { "path must not contain a fragment" }
        require(!path.contains('\\')) { "path must not contain a backslash" }
        val target = try {
            URI(baseUrl + path)
        } catch (error: URISyntaxException) {
            throw IllegalArgumentException("Invalid path", error)
        }
        require(target.rawUserInfo == null && target.rawFragment == null) {
            "path must not alter the URL authority"
        }
        val targetHost = target.host?.removeSurrounding("[", "]")
        val targetPort = effectivePort(target.scheme, target.port)
        require(target.scheme.equals(baseHttpUrl.scheme, ignoreCase = true) &&
            targetHost?.equals(baseHttpUrl.host, ignoreCase = true) == true &&
            targetPort == baseHttpUrl.port
        ) {
            "path must not alter the URL authority"
        }
        val rawSegments = target.rawPath.orEmpty().split('/')
        require(rawSegments.none { segment ->
            val decoded = decodePercentEscapes(segment)
            decoded.split('/', '\\').any { it == "." || it == ".." }
        }) {
            "path must not contain dot traversal"
        }
        return target.toASCIIString().toHttpUrl()
    }

    // ── WebSocket credentials and URL ─────────────────────────────────────

    private fun credentialFor(gen: Int): WsCredential {
        ensureCurrent(gen)
        // A dashboard session cookie lives behind a short-lived WS ticket; a loopback token
        // travels as the legacy `token` query parameter.
        if (cookieJar.hasAuthCookiesFor(ticketUrl())) {
            val ticket = try {
                mintTicket(gen)
            } catch (error: DashboardHttpException) {
                if (token.isNotEmpty() && error.statusCode in 401..404) {
                    return WsCredential(token, ticket = false)
                }
                throw error
            } catch (error: DashboardProtocolException) {
                if (token.isNotEmpty()) return WsCredential(token, ticket = false)
                throw error
            }
            ensureCurrent(gen)
            return WsCredential(ticket, ticket = true)
        }
        if (token.isNotEmpty()) return WsCredential(token, ticket = false)
        return WsCredential("", ticket = false)
    }

    private fun mintTicket(gen: Int): String {
        ensureCurrent(gen)
        val result = execute("POST", TICKET_PATH, JSONObject(), sendBearer = false)
        ensureCurrent(gen)
        val ticket = if (result.isNull("ticket")) "" else result.optString("ticket").trim()
        if (ticket.isEmpty()) throw DashboardProtocolException()
        return ticket
    }

    private fun ticketUrl(): HttpUrl =
        baseHttpUrl.newBuilder().addPathSegments("api/auth/ws-ticket").build()

    private fun buildSocketRequest(credential: WsCredential): Request {
        // HttpUrl only accepts http/https; build the handshake URL first, then swap the scheme.
        val httpBuilder = "$baseUrl$WS_PATH".toHttpUrl().newBuilder()
        if (credential.value.isNotEmpty()) {
            httpBuilder.addQueryParameter(if (credential.ticket) "ticket" else "token", credential.value)
        }
        val wsUrl = httpBuilder.build().toString()
            .replaceBefore("://", if (baseHttpUrl.scheme == "https") "wss" else "ws")
        val request = Request.Builder().url(wsUrl)
        if (token.isNotEmpty()) request.header("Authorization", "Bearer $token")
        return request.build()
    }

    // ── Handshake / RPC plumbing ─────────────────────────────────────────

    private fun beginConnection(): Int {
        var oldSocket: WebSocket? = null
        var oldWaiter: CompletableFuture<JSONObject>? = null
        var gen = 0
        synchronized(stateLock) {
            if (closed) throw DashboardClosedException()
            gen = generation.incrementAndGet()
            oldSocket = socket
            socket = null
            oldWaiter = readyWaiter
            readyWaiter = null
            connected = false
            ready = false
        }
        oldWaiter?.completeExceptionally(DashboardDisconnectedException())
        failPending(DashboardDisconnectedException())
        serverRequestGenerations.clear()
        runCatching { oldSocket?.cancel() }
        return gen
    }

    private fun negotiateCapabilities(gen: Int) {
        ensureCurrent(gen)
        val params = JSONObject().put("server_requests", true)
        val call = try {
            startRequest("client.capabilities", params, gen)
        } catch (error: DashboardClosedException) {
            throw error
        } catch (error: DashboardDisconnectedException) {
            throw error
        } catch (error: IOException) {
            return
        }
        try {
            call.future.get(CAPABILITY_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            pending.remove(call.id)
        } catch (error: ExecutionException) {
            val cause = error.cause
            if (cause is DashboardClosedException) throw cause
            if (cause is DashboardDisconnectedException) throw cause
            // An older gateway refusing client.capabilities (-32601) is not fatal.
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw DashboardDisconnectedException()
        }
    }

    private fun startRequest(method: String, params: JSONObject, gen: Int): PendingCall {
        ensureCurrent(gen)
        val id = "dash-${requestIds.incrementAndGet()}"
        val frame = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
        val call = PendingCall(id, method, CompletableFuture<JSONObject>())
        pending[id] = call
        var sent = false
        try {
            synchronized(stateLock) {
                if (closed) {
                    pending.remove(id)
                    throw DashboardClosedException()
                }
                if (generation.get() != gen || !connected) {
                    pending.remove(id)
                    throw DashboardDisconnectedException()
                }
                val ws = socket
                sent = ws != null && ws.send(frame.toString())
            }
        } catch (error: RuntimeException) {
            pending.remove(id)
            throw DashboardDisconnectedException()
        }
        if (!sent) {
            pending.remove(id)
            throw DashboardDisconnectedException()
        }
        return call
    }

    private fun sendFrame(frame: JSONObject, owner: Int): Boolean {
        synchronized(stateLock) {
            if (closed || !connected || generation.get() != owner) return false
            val ws = socket ?: return false
            return try {
                ws.send(frame.toString())
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    private fun ensureCurrent(gen: Int) {
        synchronized(stateLock) {
            if (closed) throw DashboardClosedException()
            if (generation.get() != gen) throw DashboardDisconnectedException()
        }
    }

    private fun ensureOpen() {
        if (closed) throw DashboardClosedException()
    }

    private fun abortConnection(gen: Int, error: IOException) {
        var ws: WebSocket? = null
        var waiter: CompletableFuture<JSONObject>? = null
        synchronized(stateLock) {
            if (generation.get() != gen) return
            generation.incrementAndGet()
            connected = false
            ready = false
            ws = socket
            socket = null
            waiter = readyWaiter
            readyWaiter = null
        }
        runCatching { ws?.cancel() }
        waiter?.completeExceptionally(error)
        failPending(error)
        serverRequestGenerations.clear()
    }

    private fun failPending(error: IOException) {
        val snapshot = ArrayList(pending.entries)
        pending.clear()
        for ((_, call) in snapshot) {
            call.future.completeExceptionally(error)
        }
    }

    private fun handleDisconnect(gen: Int, code: Int) {
        var wasReady = false
        var waiter: CompletableFuture<JSONObject>? = null
        synchronized(stateLock) {
            if (closed || generation.get() != gen) return
            generation.incrementAndGet()
            connected = false
            wasReady = ready
            ready = false
            socket = null
            waiter = readyWaiter
            readyWaiter = null
        }
        waiter?.completeExceptionally(DashboardConnectionException(code))
        failPending(DashboardDisconnectedException())
        serverRequestGenerations.clear()
        if (wasReady) {
            dispatchEvent("connection.closed", JSONObject().put("code", code))
        }
    }

    private fun connectionFailure(cause: Throwable?): IOException = when (cause) {
        is DashboardClosedException -> cause
        is DashboardHttpException -> cause
        is DashboardProtocolException -> cause
        is DashboardConnectionException -> cause
        is DashboardDisconnectedException -> cause
        else -> DashboardConnectionException()
    }

    private fun rpcFailure(cause: Throwable?): IOException {
        if (cause is DashboardClosedException || cause is DashboardDisconnectedException) {
            return cause
        }
        return cause as? DashboardRpcException ?: DashboardDisconnectedException()
    }

    // ── Inbound frames ───────────────────────────────────────────────────

    private inner class SocketListener(private val gen: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val url = response.request.url
            if (url.scheme != baseHttpUrl.scheme ||
                url.host != baseHttpUrl.host ||
                url.port != baseHttpUrl.port
            ) {
                runCatching { webSocket.close(1008, "") }
                handleDisconnect(gen, 0)
                return
            }
            synchronized(stateLock) {
                if (closed || generation.get() != gen) {
                    runCatching { webSocket.close(1000, "") }
                    return
                }
                socket = webSocket
                connected = true
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            synchronized(stateLock) {
                if (closed || generation.get() != gen) return
            }
            handleFrame(text, gen)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching {
                val safeCode = if (code in 1000..4999) code else 1000
                webSocket.close(safeCode, "")
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            handleDisconnect(gen, code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            handleDisconnect(gen, response?.code ?: 0)
        }
    }

    private fun handleFrame(text: String, gen: Int) {
        if (!isCurrent(gen)) return
        val frame = try {
            JSONObject(text)
        } catch (error: JSONException) {
            return
        }
        val hasId = frame.has("id") && !frame.isNull("id")
        val id = if (hasId) frame.get("id").toString() else null
        val method = if (frame.isNull("method")) {
            null
        } else {
            frame.optString("method").takeIf { it.isNotBlank() }
        }
        if (id != null && id.isNotBlank() && method != null) {
            handleServerRequest(frame, id, method, gen)
            return
        }
        if (id != null) {
            handleResponse(id, frame, gen)
            return
        }
        if (method != null) {
            handleNotification(method, frame, gen)
        }
    }

    private fun handleNotification(method: String, frame: JSONObject, gen: Int) {
        if (!isCurrent(gen)) return
        val params = frame.optJSONObject("params") ?: JSONObject()
        if (method == "gateway.ready") {
            if (isCurrent(gen)) finishReady(gen, params)
            return
        }
        if (method == "event") {
            val type = if (params.isNull("type")) {
                null
            } else {
                params.optString("type").takeIf { it.isNotBlank() }
            } ?: return
            if (type == "gateway.ready") {
                if (isCurrent(gen)) finishReady(gen, params)
                return
            }
            dispatchEvent(type, params)
            return
        }
        dispatchEvent(method, params)
    }

    private fun finishReady(gen: Int, params: JSONObject) {
        var waiter: CompletableFuture<JSONObject>? = null
        synchronized(stateLock) {
            if (closed || generation.get() != gen) return
            ready = true
            waiter = readyWaiter
            readyWaiter = null
        }
        dispatchEvent("gateway.ready", params)
        waiter?.complete(params.optJSONObject("payload") ?: params)
    }

    private fun handleResponse(id: String, frame: JSONObject, gen: Int) {
        val call = pending.remove(id) ?: return
        if (frame.has("error") && !frame.isNull("error")) {
            val code = frame.optJSONObject("error")?.optInt("code", 0) ?: 0
            call.future.completeExceptionally(DashboardRpcException(code))
            return
        }
        val raw = if (frame.has("result")) frame.get("result") else null
        val result = when (raw) {
            is JSONObject -> raw
            is JSONArray -> JSONObject().put("items", raw)
            null, JSONObject.NULL -> JSONObject()
            else -> JSONObject().put("value", raw)
        }
        deliverOpenRequests(result, gen)
        call.future.complete(result)
    }

    private fun handleServerRequest(frame: JSONObject, id: String, method: String, gen: Int) {
        if (!isCurrent(gen)) return
        serverRequestGenerations[id] = gen
        if (!isSupportedServerRequest(method)) {
            respondError(id, -32601, "unsupported server request")
            return
        }
        dispatchEvent("server.request", frame)
    }

    private fun deliverOpenRequests(result: JSONObject, gen: Int) {
        val seen = HashSet<String>()
        fun deliver(request: Any?) {
            val obj = request as? JSONObject ?: return
            if (obj.isNull("id") || obj.isNull("method")) return
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return
            val method = obj.optString("method").takeIf { it.isNotBlank() } ?: return
            if (!seen.add(id)) return
            serverRequestGenerations[id] = gen
            val frame = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("method", method)
                .put("params", obj.optJSONObject("params") ?: JSONObject())
                .put("replayed", true)
            if (!isSupportedServerRequest(method)) {
                respondError(id, -32601, "unsupported server request")
                return
            }
            dispatchEvent("server.request", frame)
        }
        fun visit(value: Any?) {
            when (value) {
                is JSONArray -> for (index in 0 until value.length()) {
                    deliver(value.opt(index))
                }
                is JSONObject -> {
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val entry = value.opt(keys.next())
                        if (entry is JSONObject) deliver(entry)
                    }
                }
            }
        }
        visit(result.opt("open_requests"))
        visit(result.opt("inflight"))
        visit(result.opt("in_flight"))
        val replays = result.optJSONArray("per_session_replay")
        if (replays != null) {
            for (index in 0 until replays.length()) {
                val session = replays.optJSONObject(index) ?: continue
                visit(session.opt("open_requests"))
                visit(session.opt("inflight"))
                visit(session.opt("in_flight"))
            }
        }
    }

    private fun isCurrent(gen: Int): Boolean = synchronized(stateLock) {
        !closed && generation.get() == gen
    }

    /** The current socket generation for an unanswered [id]; a failed send keeps it retryable. */
    private fun claimServerRequest(id: String): Int? {
        val owner = serverRequestGenerations[id] ?: return null
        return synchronized(stateLock) {
            if (!closed && generation.get() == owner) owner else null
        }
    }

    private fun dispatchEvent(name: String, payload: JSONObject) {
        val callback = eventCallback ?: return
        try {
            callbacks.execute {
                if (closed) return@execute
                try {
                    callback(name, payload)
                } catch (_: RuntimeException) {
                    // A consumer callback must never break the socket read loop.
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closing concurrently; no callback is owed.
        }
    }

    // ── Profile / method / path policy ───────────────────────────────────

    private fun decoratePath(path: String): String {
        if (profile.isEmpty()) return path
        val pathOnly = path.substringBefore('?')
        if (!isProfileScopedRestPath(pathOnly)) return path
        if (hasQueryParameter(path, "profile")) return path
        val separator = if (path.contains('?')) '&' else '?'
        return path + separator + "profile=" +
            URLEncoder.encode(profile, "UTF-8").replace("+", "%20")
    }

    private fun decorateParams(method: String, params: JSONObject): JSONObject {
        if (profile.isEmpty() || method !in PROFILE_SCOPED_METHODS || params.has("profile")) {
            return params
        }
        val copy = JSONObject()
        val keys = params.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            copy.put(key, params.get(key))
        }
        return copy.put("profile", profile)
    }

    private fun isProfileScopedRestPath(path: String): Boolean =
        REST_PROFILE_SCOPED_PREFIXES.any { prefix -> path == prefix || path.startsWith("$prefix/") } ||
            path in REST_PROFILE_SCOPED_EXACT

    private fun hasQueryParameter(path: String, name: String): Boolean {
        val query = path.substringAfter('?', "")
        if (query.isEmpty()) return false
        return query.split('&').any { part ->
            val key = part.substringBefore('=').trim()
            key == name
        }
    }

    private fun isSupportedServerRequest(method: String): Boolean =
        method in SUPPORTED_SERVER_REQUESTS

    // ── Value normalization ──────────────────────────────────────────────

    private fun normalizeMethod(method: String): String {
        val normalized = method.trim().uppercase()
        require(normalized in ALLOWED_HTTP_METHODS) { "Unsupported HTTP method" }
        return normalized
    }

    private fun normalizeRpcMethod(method: String): String {
        val value = method.trim()
        require(value.isNotEmpty()) { "RPC method must not be blank" }
        require(value.all { it.code in 33..126 }) { "RPC method contains invalid characters" }
        return value
    }

    private fun normalizeToken(raw: String): String {
        val value = raw.trim()
        require(value.all { it.code in 33..126 }) { "Token contains invalid characters" }
        return value
    }

    private fun decodePercentEscapes(value: String): String {
        if (!value.contains('%')) return value
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '%' && index + 2 < value.length) {
                val high = hexDigit(value[index + 1])
                val low = hexDigit(value[index + 2])
                if (high >= 0 && low >= 0) {
                    out.append(((high shl 4) or low).toChar())
                    index += 3
                    continue
                }
            }
            out.append(char)
            index++
        }
        return out.toString()
    }

    private fun hexDigit(char: Char): Int = when (char) {
        in '0'..'9' -> char - '0'
        in 'a'..'f' -> char - 'a' + 10
        in 'A'..'F' -> char - 'A' + 10
        else -> -1
    }

    private fun effectivePort(scheme: String?, port: Int): Int =
        if (port != -1) port else if (scheme.equals("https", ignoreCase = true)) 443 else 80

    private fun normalizeProfile(raw: String): String {
        val value = raw.trim()
        require(value.none { it < ' ' || it == '\u007f' }) { "Profile contains invalid characters" }
        return value
    }

    private fun readBounded(input: InputStream, limit: Int): String {
        val output = ByteArrayOutputStream(minOf(limit, 16 * 1024))
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw DashboardProtocolException()
            output.write(buffer, 0, read)
        }
        return String(output.toByteArray(), Charsets.UTF_8)
    }

    private fun parseObject(payload: String): JSONObject {
        val text = payload.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return JSONObject()
        return try {
            when (text[0]) {
                '{' -> JSONObject(text)
                '[' -> JSONObject().put("items", JSONArray(text))
                else -> throw DashboardProtocolException()
            }
        } catch (error: JSONException) {
            throw DashboardProtocolException()
        }
    }

    private data class WsCredential(val value: String, val ticket: Boolean)

    private class PendingCall(
        val id: String,
        val method: String,
        val future: CompletableFuture<JSONObject>,
    )

    private companion object {
        private const val LOGIN_PATH = "/auth/password-login"
        private const val TICKET_PATH = "/api/auth/ws-ticket"
        private const val WS_PATH = "/api/ws"
        private const val ACCEPT_JSON = "application/json"
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val CAPABILITY_TIMEOUT_MS = 5_000
        private const val REQUEST_READ_TIMEOUT_MS = 120_000
        private const val RPC_TIMEOUT_MS = 30_000
        private const val PING_INTERVAL_MS = 30_000
        private val ALLOWED_HTTP_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(JSON_MEDIA_TYPE)
        // Only approvals have a UI today. Every other inbound request is rejected immediately so
        // the gateway never waits on a prompt the app cannot render.
        private val SUPPORTED_SERVER_REQUESTS = setOf("approval")

        /** Gateway methods whose handler resolves `params.profile`. */
        private val PROFILE_SCOPED_METHODS = setOf(
            "session.create", "session.list", "session.resume", "session.delete",
            "session.status", "session.workspace.move", "session.export", "session.archive",
            "session.active_list", "session.interrupt", "session.redirect", "session.steer",
            "session.title", "session.branch", "session.branch_whole", "session.compress",
            "session.events.since", "session.context_breakdown", "session.usage",
            "session.stats", "session.account_usage", "session.mutate",
            "model.options", "commands.catalog", "config.get", "config.set",
            "verification.status", "projects.list", "projects.create", "projects.update",
            "projects.delete", "projects.archive", "projects.add_folder",
            "projects.remove_folder", "projects.set_primary", "projects.discover_repos",
            "plugins.manage", "subagent.roster", "mcp.servers.status",
            "connectors.catalog", "connectors.accounts", "connectors.accounts.remove",
            "connectors.tools", "connectors.policy.get", "connectors.policy.set",
            "connectors.list", "connectors.connect",
            "inbox.list", "inbox.read",
            "prompt.submit", "prompt.cancel", "prompt.receipt", "prompt.btw",
            "prompt.resume_queue", "clarify.respond", "clarify.lock",
            "approval.respond", "approval.received", "approval.pending",
            "command.dispatch", "slash.exec", "image.attach_bytes", "file.attach",
            "process.list", "process.kill", "process.stop",
            "subagent.list", "subagent.tail", "subagent.interrupt", "subagent.steer",
            "pet.info", "pet.info_meta", "pet.gallery", "pet.select", "pet.remove",
            "pet.export", "pet.rename", "pet.thumb", "pet.disable", "pet.scale",
        )

        /**
         * REST management routes that accept `?profile=` (verified against hermes-mobile's
         * ProfileScopeInterceptor / Hermes Agent's web routers).
         */
        private val REST_PROFILE_SCOPED_PREFIXES = listOf(
            "/api/analytics",
            "/api/audio",
            "/api/curator",
            "/api/config",
            "/api/credentials/pool",
            "/api/cron",
            "/api/env",
            "/api/gateway",
            "/api/mcp",
            "/api/memory",
            "/api/messaging/platforms",
            "/api/messaging/catalog",
            "/api/messaging/telegram/onboarding",
            "/api/messaging/whatsapp/onboarding",
            "/api/model/info",
            "/api/model/set",
            "/api/model/auxiliary",
            "/api/model/moa",
            "/api/model/options",
            "/api/pairing",
            "/api/plugins",
            "/api/providers/custom-endpoints",
            "/api/providers/oauth",
            "/api/sessions",
            "/api/skills",
            "/api/status",
            "/api/tools/toolsets",
            "/api/webhooks",
            "/api/ops/backup",
            "/api/ops/checkpoints",
            "/api/ops/config-migrate",
            "/api/ops/debug-share",
            "/api/ops/doctor",
            "/api/ops/dump",
            "/api/ops/hooks",
            "/api/ops/import-upload",
            "/api/ops/prompt-size",
            "/api/ops/security-audit",
        )
        private val REST_PROFILE_SCOPED_EXACT = setOf(
            "/api/logs",
            "/api/portal",
            "/api/learning/graph",
            "/api/dashboard/plugins",
            "/api/dashboard/plugins/hub",
            "/api/dashboard/plugin-providers",
        )
    }
}

/**
 * In-memory jar that keeps only dashboard auth cookies and persists them as explicit JSON.
 *
 * Cookie matching is OkHttp's RFC 6265 implementation: domain, path, secure and expiry are all
 * enforced, so a cookie captured for one host/prefix is never sent to another. Values stored at
 * rest are only the recognized dashboard session/provider cookies, never a password.
 */
private class SessionCookieJar(
    initialJson: String,
    private val onChanged: (String) -> Unit,
) : CookieJar {
    private val lock = Any()
    private val cookies = ArrayList<Cookie>()

    init {
        restore(initialJson)
    }

    fun hasAuthCookiesFor(url: HttpUrl): Boolean = synchronized(lock) {
        val now = System.currentTimeMillis()
        cookies.any {
            isDashboardAuthCookieName(it.name) && it.matches(url) && !isExpired(it, now)
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            cookies.filter { it.matches(url) && !isExpired(it, now) }
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = System.currentTimeMillis()
        var authChanged = false
        var serialized: String? = null
        synchronized(lock) {
            for (cookie in cookies) {
                if (!hostAllowed(url, cookie)) continue
                val same = this.cookies.filter {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                val authCookie = isDashboardAuthCookieName(cookie.name)
                if (isExpired(cookie, now)) {
                    if (same.isNotEmpty()) {
                        this.cookies.removeAll(same)
                        if (authCookie) authChanged = true
                    }
                    continue
                }
                if (!cookie.matches(url)) continue
                if (same.isNotEmpty()) {
                    this.cookies.removeAll(same)
                }
                this.cookies.add(cookie)
                if (authCookie) authChanged = true
            }
            if (authChanged) serialized = serialize()
        }
        val encoded = serialized
        if (encoded != null) {
            try {
                onChanged(encoded)
            } catch (_: RuntimeException) {
                // A persistence callback must not break the network thread.
            }
        }
    }

    private fun isExpired(cookie: Cookie, now: Long): Boolean = cookie.expiresAt <= now

    private fun hostAllowed(url: HttpUrl, cookie: Cookie): Boolean {
        val domain = cookie.domain.lowercase()
        val host = url.host.lowercase()
        return if (cookie.hostOnly) {
            host == domain
        } else {
            host == domain || host.endsWith(".$domain")
        }
    }

    private fun serialize(): String {
        val array = JSONArray()
        for (cookie in cookies) {
            if (!isDashboardAuthCookieName(cookie.name)) continue
            if (isExpired(cookie, System.currentTimeMillis())) continue
            array.put(
                JSONObject()
                    .put("name", cookie.name)
                    .put("value", cookie.value)
                    .put("domain", cookie.domain)
                    .put("path", cookie.path)
                    .put("expiresAt", cookie.expiresAt)
                    .put("secure", cookie.secure)
                    .put("httpOnly", cookie.httpOnly)
                    .put("hostOnly", cookie.hostOnly),
            )
        }
        return JSONObject().put("cookies", array).toString()
    }

    private fun restore(raw: String) {
        if (raw.isBlank()) return
        val array = try {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed).optJSONArray("cookies") ?: JSONArray()
            }
        } catch (_: JSONException) {
            return
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            for (index in 0 until array.length()) {
                val row = array.optJSONObject(index) ?: continue
                val cookieName = row.optString("name")
                val cookieValue = row.optString("value")
                val cookieDomain = row.optString("domain")
                val cookiePath = row.optString("path").ifBlank { "/" }
                if (!isDashboardAuthCookieName(cookieName) || cookieDomain.isBlank()) continue
                if (!cookiePath.startsWith("/")) continue
                val cookie = try {
                    Cookie.Builder()
                        .name(cookieName)
                        .value(cookieValue)
                        .path(cookiePath)
                        .apply {
                            if (row.optBoolean("hostOnly", true)) {
                                hostOnlyDomain(cookieDomain)
                            } else {
                                domain(cookieDomain)
                            }
                            if (row.optBoolean("secure", false)) secure()
                            if (row.optBoolean("httpOnly", false)) httpOnly()
                            val expiry = row.optLong("expiresAt", 0L)
                            if (expiry > 0L) expiresAt(expiry)
                        }
                        .build()
                } catch (_: IllegalArgumentException) {
                    continue
                }
                if (isExpired(cookie, now)) continue
                cookies.removeAll {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                cookies.add(cookie)
            }
        }
    }

    private fun isDashboardAuthCookieName(name: String): Boolean {
        val bare = when {
            name.startsWith("__Host-") -> name.removePrefix("__Host-")
            name.startsWith("__Secure-") -> name.removePrefix("__Secure-")
            else -> name
        }
        if (bare == SESSION_COOKIE_NAME ||
            bare == SESSION_PROVIDER_COOKIE_NAME ||
            bare == WEBAPP_SIGNIN_COOKIE_NAME
        ) {
            return true
        }
        return bare.matches(
            Regex(
                "^(?:${Regex.escape(SESSION_COOKIE_NAME)}|" +
                    "${Regex.escape(SESSION_PROVIDER_COOKIE_NAME)}|" +
                    "${Regex.escape(WEBAPP_SIGNIN_COOKIE_NAME)})_[0-9a-f]{16}$",
            ),
        )
    }

    private companion object {
        private const val SESSION_COOKIE_NAME = "hermes_session_at"
        private const val SESSION_PROVIDER_COOKIE_NAME = "hermes_session_provider"
        private const val WEBAPP_SIGNIN_COOKIE_NAME = "hermes_webapp_signin"
    }
}
