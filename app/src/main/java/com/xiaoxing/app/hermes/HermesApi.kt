package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder

/**
 * Blocking client for the Hermes gateway HTTP API.
 *
 * The upstream gateway serves JSON objects and OpenAI-style list envelopes. A response whose
 * top-level value is an array is wrapped as `{"items": [...]}` so [request] always returns an
 * object; use [array] for the gateway's actual `data` / `jobs` envelopes.
 *
 * Security boundaries:
 *  - remote gateways must use HTTPS; plain HTTP is accepted only for literal loopback hosts;
 *  - credentials, queries and fragments are rejected in the base URL;
 *  - redirects are never followed;
 *  - `Authorization` is only sent to the configured origin;
 *  - errors expose only the HTTP status code, never the response body or the token.
 */
class HermesApi(baseUrl: String, token: String = "") : Closeable {

    val baseUrl: String = normalizedBase(baseUrl)

    private val token: String = normalizeToken(token)
    private val connectionsLock = Any()
    private val connections = LinkedHashSet<HttpURLConnection>()

    @Volatile
    private var closed = false

    /**
     * Execute one request synchronously.
     *
     * @param method HTTP method (GET, POST, PUT, PATCH, DELETE).
     * @param path absolute path beginning with `/`; the base URL path prefix is preserved.
     * @param body optional JSON object sent as `application/json; charset=utf-8`.
     * @param idempotencyKey optional `Idempotency-Key` (1..255 visible ASCII characters).
     */
    fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        idempotencyKey: String? = null,
    ): JSONObject = requestInternal(method, path, body, idempotencyKey, emptyMap())

    /** Execute a JSON request with the two additional headers used by Anthropic Messages. */
    fun requestWithHeaders(method: String, path: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        require(headers.keys.all { it.equals("x-api-key", ignoreCase = true) || it.equals("anthropic-version", ignoreCase = true) }) {
            "Unsupported request header"
        }
        require(headers.values.all { value -> value.isNotBlank() && value.none { it < ' ' || it == '\u007f' } }) {
            "Invalid request header value"
        }
        return requestInternal(method, path, body, null, headers)
    }

    private fun requestInternal(
        method: String,
        path: String,
        body: JSONObject?,
        idempotencyKey: String?,
        headers: Map<String, String>,
    ): JSONObject {
        val httpMethod = normalizeMethod(method)
        validateIdempotencyKey(idempotencyKey)
        val bodyBytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        if (bodyBytes != null && bodyBytes.size > MAX_REQUEST_BODY_BYTES) {
            throw IllegalArgumentException("Request body exceeds size limit")
        }

        val connection = open(httpMethod, path, ACCEPT_JSON, REQUEST_READ_TIMEOUT_MS)
        try {
            headers.forEach(connection::setRequestProperty)
            if (idempotencyKey != null) {
                connection.setRequestProperty("Idempotency-Key", idempotencyKey)
            }
            if (bodyBytes != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bodyBytes.size)
                connection.outputStream.use { it.write(bodyBytes) }
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                runCatching { connection.errorStream?.close() }
                throw HermesApiException(status)
            }
            val contentType = mediaType(connection)
            val payload = connection.inputStream.use { readBounded(it, MAX_RESPONSE_BYTES) }
            if (payload.isNotBlank() && contentType != "application/json") {
                throw IOException("Unexpected response content type")
            }
            return parseResponseObject(payload)
        } catch (error: IOException) {
            if (closed) throw IOException("HermesApi is closed", error)
            throw error
        } finally {
            release(connection)
        }
    }

    /**
     * Read a JSON array from [path].
     *
     * Checks [key] first, then the gateway's standard envelope keys (`data`, `items`, `jobs`),
     * and finally accepts a response containing exactly one root-level array.
     */
    fun array(path: String, key: String): JSONArray {
        val payload = request("GET", path)
        val name = key.trim()
        if (name.isNotEmpty()) {
            payload.optJSONArray(name)?.let { return it }
        }
        for (candidate in ENVELOPE_ARRAY_KEYS) {
            if (candidate != name) {
                payload.optJSONArray(candidate)?.let { return it }
            }
        }
        val arrays = ArrayList<JSONArray>(2)
        val names = payload.keys()
        while (names.hasNext()) {
            payload.optJSONArray(names.next())?.let { arrays.add(it) }
        }
        return when (arrays.size) {
            1 -> arrays[0]
            0 -> throw JSONException("Response does not contain a JSON array")
            else -> throw JSONException("Response contains multiple JSON arrays; specify a key")
        }
    }

    /**
     * Consume `GET /v1/runs/{runId}/events` (SSE) until the stream closes.
     *
     * The gateway puts the event name in the SSE `event:` line for session streams and inside
     * the JSON payload's `event` field for run streams. Both representations are supported:
     * the SSE field wins when present, then JSON `event`, then JSON `type`, then `message`.
     * Comment-only frames (`: open`, `: keepalive`, `: stream closed`) are ignored by [readSse].
     *
     * @param lastSeq highest event sequence already applied by the caller; `-1` (default) starts
     * from the beginning. Sent as `Last-Event-ID` and used to suppress replayed frames within
     * this stream.
     * @param onEvent invoked for every data frame; its JSON object is never null. When the SSE
     * frame carries an `id:` sequence and the JSON payload has no `seq`, `seq` is added.
     */
    fun stream(
        runId: String,
        lastSeq: Long = -1,
        onEvent: (String, JSONObject) -> Unit,
    ) {
        require(runId.isNotBlank()) { "runId must not be blank" }
        require(lastSeq >= -1) { "lastSeq must be -1 or a non-negative sequence" }
        val path = "/v1/runs/${segment(runId)}/events"
        val connection = open("GET", path, ACCEPT_EVENT_STREAM, STREAM_READ_TIMEOUT_MS)
        try {
            connection.setRequestProperty("Cache-Control", "no-cache")
            if (lastSeq >= 0) {
                connection.setRequestProperty("Last-Event-ID", lastSeq.toString())
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                runCatching { connection.errorStream?.close() }
                throw HermesApiException(status)
            }
            if (mediaType(connection) != "text/event-stream") {
                throw IOException("Unexpected response content type")
            }
            var highestSeq = lastSeq
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                readSse(reader) { frame ->
                    val payload = parseStreamObject(frame.data)
                    if (!payload.has("seq") && frame.id.isNotBlank()) {
                        frame.id.trim().toLongOrNull()?.let { payload.put("seq", it) }
                    }
                    if (payload.has("seq")) {
                        val seq = payload.optLong("seq", Long.MIN_VALUE)
                        if (seq != Long.MIN_VALUE) {
                            if (seq <= highestSeq) return@readSse
                            highestSeq = seq
                        }
                    }
                    val name = frame.event
                        .ifBlank { payload.optString("event") }
                        .ifBlank { payload.optString("type") }
                        .ifBlank { "message" }
                    onEvent(name, payload)
                }
            }
        } catch (error: IOException) {
            if (closed) throw IOException("HermesApi is closed", error)
            throw error
        } finally {
            release(connection)
        }
    }

    /**
     * Cancel this client's in-flight connections. Other [HermesApi] instances are unaffected.
     * Requests started after close fail immediately.
     */
    override fun close() {
        val snapshot: List<HttpURLConnection>
        synchronized(connectionsLock) {
            if (closed) return
            closed = true
            snapshot = connections.toList()
            connections.clear()
        }
        for (connection in snapshot) {
            runCatching { connection.disconnect() }
        }
    }

    private fun open(
        method: String,
        path: String,
        accept: String,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        synchronized(connectionsLock) {
            if (closed) throw IOException("HermesApi is closed")
        }
        val uri = buildUrl(path)
        val connection = uri.toURL().openConnection() as HttpURLConnection
        applyHttpMethod(connection, method)
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Accept", accept)
        if (token.isNotEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer $token")
        }
        synchronized(connectionsLock) {
            if (closed) {
                connection.disconnect()
                throw IOException("HermesApi is closed")
            }
            connections.add(connection)
        }
        return connection
    }

    private fun release(connection: HttpURLConnection) {
        synchronized(connectionsLock) {
            connections.remove(connection)
        }
        runCatching { connection.disconnect() }
    }

    private fun buildUrl(path: String): URI {
        require(path.startsWith("/")) { "path must begin with '/'" }
        require(!path.startsWith("//")) { "path must not be protocol-relative" }
        require(path.none { it == '\r' || it == '\n' || it == '\u0000' }) {
            "path contains control characters"
        }
        require(!path.contains('#')) { "path must not contain a fragment" }
        require(!path.contains('\\')) { "path must not contain a backslash" }
        val base = try {
            URI(baseUrl)
        } catch (error: URISyntaxException) {
            throw IllegalArgumentException("Invalid base URL", error)
        }
        val target = try {
            URI(baseUrl + path)
        } catch (error: URISyntaxException) {
            throw IllegalArgumentException("Invalid path", error)
        }
        require(target.rawUserInfo == null && target.rawFragment == null) {
            "path must not alter the URL authority"
        }
        require(target.scheme == base.scheme &&
            target.host == base.host &&
            target.port == base.port) {
            "path must not alter the URL authority"
        }
        return target
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val REQUEST_READ_TIMEOUT_MS = 120_000
        private const val STREAM_READ_TIMEOUT_MS = 120_000
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val MAX_REQUEST_BODY_BYTES = 8 * 1024 * 1024
        private const val ACCEPT_JSON = "application/json"
        private const val ACCEPT_EVENT_STREAM = "text/event-stream"
        private val ENVELOPE_ARRAY_KEYS = listOf("data", "items", "jobs")

        /**
         * Validate and canonicalize a gateway base URL.
         *
         * Accepted: `https://host[:port][/prefix]`, and plain `http://` only when the host is
         * literally `127.0.0.1`, `localhost` or `::1`. Credentials, queries, fragments and
         * non-HTTP schemes are rejected. A trailing slash is removed so paths can be appended.
         */
        @JvmStatic
        fun normalizedBase(raw: String): String {
            val value = raw.trim()
            require(value.isNotEmpty()) { "Base URL must not be empty" }
            require(value.none { it < ' ' || it == '\u007f' }) {
                "Base URL contains control characters"
            }
            val uri = try {
                URI(value)
            } catch (error: URISyntaxException) {
                throw IllegalArgumentException("Invalid base URL", error)
            }
            require(uri.isAbsolute && !uri.isOpaque) { "Base URL must be absolute" }
            val scheme = (uri.scheme ?: throw IllegalArgumentException("Base URL needs a scheme"))
                .lowercase()
            require(scheme == "https" || scheme == "http") {
                "Base URL must use https or loopback http"
            }
            require(uri.rawUserInfo == null) { "Base URL must not contain credentials" }
            require(uri.rawQuery == null && uri.rawFragment == null) {
                "Base URL must not contain a query or fragment"
            }

            val rawHost = uri.host ?: throw IllegalArgumentException("Base URL needs a host")
            val host = rawHost.removeSurrounding("[", "]").lowercase()
            require(host.isNotEmpty()) { "Base URL needs a host" }
            require(host.none { it == '%' || it == '@' || it == '/' || it == '\\' || it.isWhitespace() }) {
                "Base URL host is invalid"
            }

            val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
            require(scheme == "https" || loopback) {
                "Plain HTTP is only allowed for literal loopback hosts"
            }

            val port = uri.port
            require(port == -1 || port in 1..65535) { "Base URL port is invalid" }

            var path = uri.rawPath ?: ""
            require(path.isEmpty() || path.startsWith("/")) { "Base URL path is invalid" }
            require(path.none { it < ' ' || it == '\u007f' || it == '\\' }) {
                "Base URL path is invalid"
            }
            while (path.endsWith("/")) {
                path = path.dropLast(1)
            }

            val authority = if (host.contains(':')) "[$host]" else host
            val portPart = if (port == -1) "" else ":$port"
            return "$scheme://$authority$portPart$path"
        }

        /** Percent-encode one path segment (slashes, spaces and non-ASCII included). */
        @JvmStatic
        fun segment(value: String): String {
            require(!containsDotTraversal(value)) {
                "path segment must not contain dot traversal"
            }
            return URLEncoder.encode(value, "UTF-8")
                .replace("+", "%20")
                .replace("%7E", "~")
                .replace("%7e", "~")
        }

        /** Companion entry point for [readSse] (the top-level function is the primary one). */
        @JvmStatic
        fun readSse(reader: BufferedReader, onFrame: (SseFrame) -> Unit) {
            parseSse(reader, onFrame)
        }
    }
}

/** One decoded SSE frame. [event] is empty when the stream did not send an `event:` field. */
data class SseFrame(val event: String, val data: String, val id: String = "")

/**
 * Read Server-Sent Events from [reader] until EOF.
 *
 * Handles comments, `event:`/`data:` fields, multiline data (joined with `\n`), CRLF / LF / CR
 * line endings, and dispatches a pending frame at EOF. Comment-only keepalives never reach
 * [onFrame]. Input is bounded: an individual line may not exceed 1 MiB and one event's data may
 * not exceed 4 MiB.
 */
fun readSse(reader: BufferedReader, onFrame: (SseFrame) -> Unit) {
    parseSse(reader, onFrame)
}

/** A non-2xx gateway response, reduced to its status code. The body is never exposed. */
class HermesApiException(val statusCode: Int) : IOException("HTTP $statusCode")

private const val MAX_SSE_LINE_CHARS = 1024 * 1024
private const val MAX_SSE_DATA_CHARS = 4 * 1024 * 1024
private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")

private fun parseSse(reader: BufferedReader, onFrame: (SseFrame) -> Unit) {
    var event = StringBuilder()
    var data: StringBuilder? = null
    var lastEventId = ""
    var firstLine = true

    fun dispatch() {
        val payload = data ?: return
        var text = payload.toString()
        if (text.endsWith("\n")) text = text.dropLast(1)
        val frame = SseFrame(event.toString(), text, lastEventId)
        event = StringBuilder()
        data = null
        onFrame(frame)
    }

    while (true) {
        var line = readSseLine(reader) ?: break
        if (firstLine) {
            firstLine = false
            if (line.startsWith("\uFEFF")) line = line.substring(1)
        }
        if (line.isEmpty()) {
            dispatch()
            continue
        }
        if (line[0] == ':') continue

        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)

        when (field) {
            "event" -> {
                event.setLength(0)
                event.append(value)
            }
            "id" -> {
                lastEventId = value
            }
            "data" -> {
                val buffer = data ?: StringBuilder().also { data = it }
                if (value.length > MAX_SSE_DATA_CHARS - buffer.length - 1) {
                    throw IOException("SSE event exceeds size limit")
                }
                buffer.append(value).append('\n')
            }
            // `retry` and unknown fields are ignored.
        }
    }
    if (data != null) dispatch()
}

private fun readSseLine(reader: BufferedReader): String? {
    val line = StringBuilder()
    var sawInput = false
    while (true) {
        val code = reader.read()
        if (code == -1) {
            if (!sawInput) return null
            break
        }
        sawInput = true
        if (code == '\n'.code) break
        if (code == '\r'.code) {
            reader.mark(1)
            val next = reader.read()
            if (next != -1 && next != '\n'.code) reader.reset()
            break
        }
        if (line.length >= MAX_SSE_LINE_CHARS) {
            throw IOException("SSE line exceeds size limit")
        }
        line.append(code.toChar())
    }
    return line.toString()
}

private fun containsDotTraversal(value: String): Boolean {
    val decoded = decodePercentEscapes(value)
    return decoded.split('/', '\\').any { it == "." || it == ".." }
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

private fun mediaType(connection: HttpURLConnection): String? {
    return connection.contentType
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase()
        ?.ifEmpty { null }
}

private fun applyHttpMethod(connection: HttpURLConnection, method: String) {
    try {
        connection.requestMethod = method
        return
    } catch (error: ProtocolException) {
        if (method != "PATCH") throw error
    }
    // HttpURLConnection's documented method list omits PATCH on Android/JVM even though the
    // protected `method` field is what the request writer reads. Set that field directly so the
    // gateway's PATCH /api/sessions/{id} and /api/jobs/{id} routes remain reachable.
    try {
        val field = HttpURLConnection::class.java.getDeclaredField("method")
        field.isAccessible = true
        field.set(connection, method)
    } catch (error: ReflectiveOperationException) {
        throw IllegalArgumentException("HTTP PATCH is not supported on this platform", error)
    } catch (error: RuntimeException) {
        throw IllegalArgumentException("HTTP PATCH is not supported on this platform", error)
    }
}

private fun normalizeMethod(method: String): String {
    val normalized = method.trim().uppercase()
    require(normalized in ALLOWED_METHODS) { "Unsupported HTTP method" }
    return normalized
}

private fun validateIdempotencyKey(key: String?) {
    if (key == null) return
    require(key.isNotEmpty() && key.length <= 255) {
        "Idempotency-Key must be 1-255 visible ASCII characters"
    }
    require(key.all { it.code in 33..126 }) {
        "Idempotency-Key must be 1-255 visible ASCII characters"
    }
}

private fun normalizeToken(raw: String): String {
    val value = raw.trim()
    require(value.none { it < ' ' || it == '\u007f' }) { "Token contains invalid characters" }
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
        if (total > limit) throw IOException("Response exceeds size limit")
        output.write(buffer, 0, read)
    }
    return String(output.toByteArray(), Charsets.UTF_8)
}

private fun parseResponseObject(payload: String): JSONObject {
    val text = payload.removePrefix("\uFEFF").trim()
    if (text.isEmpty()) return JSONObject()
    return when (text[0]) {
        '{' -> try {
            JSONObject(text)
        } catch (error: JSONException) {
            throw IOException("Invalid JSON response", error)
        }
        '[' -> try {
            JSONObject().put("items", JSONArray(text))
        } catch (error: JSONException) {
            throw IOException("Invalid JSON response", error)
        }
        else -> throw IOException("Invalid JSON response")
    }
}

private fun parseStreamObject(payload: String): JSONObject {
    val text = payload.removePrefix("\uFEFF").trim()
    if (text.isEmpty()) return JSONObject()
    return when (text[0]) {
        '{' -> JSONObject(text)
        '[' -> JSONObject().put("items", JSONArray(text))
        else -> JSONObject().put("value", text)
    }
}
