package com.xiaoxing.app.hermes

import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class DashboardClientTest {

    @Test fun thirdPartyChangesAreScopedAndDoNotReuseTheGatewayToken() {
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/root").toString(), token = "gateway-test", profile = "work")
            val row = com.xiaoxing.app.hermes.runtime.ModelEndpoint("demo", "team/chat", "https://example.com/v1")
            val response = """{"ok":true,"current":{"provider":"xiaoxing-demo","model":"team/chat"},"endpoints":[{"id":"xiaoxing-demo","model":"team/chat","base_url":"https://example.com/v1","is_current":true}]}"""
            server.enqueue(MockResponse().setBody("""{"endpoints":[],"current":{}}"""))
            server.enqueue(MockResponse().setBody(response))
            val models = DashboardModels.save(client, row, "provider-test", false)
            assertEquals(row.slug, models.provider)
            assertEquals(row, models.endpoints.single())
            assertEquals("work", server.takeRequest().requestUrl?.queryParameter("profile"))
            val write = server.takeRequest()
            assertEquals("/root/api/providers/custom-endpoints?profile=work", write.path)
            val body = JSONObject(write.body.readUtf8())
            assertEquals("provider-test", body.getString("api_key"))
            assertTrue(body.getBoolean("make_default"))
            assertEquals("Bearer gateway-test", write.getHeader("Authorization"))
            server.enqueue(MockResponse().setBody(response))
            assertThrows(IllegalArgumentException::class.java) {
                DashboardModels.save(client, row.copy(url = "https://new.invalid/v1"), "", false)
            }
            assertEquals(3, server.requestCount)
            client.close()
        }
    }

    @Test
    fun passwordLoginPersistsOnlySessionCookiesAndConnectsWithTicket() {
        MockWebServer().use { server ->
            val credentials = AtomicReference("")
            val client = DashboardClient(
                baseUrl = server.url("/hermes").toString(),
                cookies = "",
                onCredentials = { credentials.set(it) },
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Set-Cookie", "hermes_session_at=sess-1; Path=/hermes; HttpOnly")
                    .setBody("""{"status":"ok"}"""),
            )
            server.enqueue(MockResponse().setBody("""{"ticket":"ticket-1","ttl_seconds":30}"""))
            server.enqueue(readySocket())

            client.passwordLogin("alice", "secret-pass")
            val stored = JSONObject(credentials.get())
            val cookieRows = stored.getJSONArray("cookies")
            assertEquals(1, cookieRows.length())
            assertEquals("hermes_session_at", cookieRows.getJSONObject(0).getString("name"))
            assertEquals("sess-1", cookieRows.getJSONObject(0).getString("value"))
            assertFalse(credentials.get().contains("secret-pass"))

            val events = CopyOnWriteArrayList<Pair<String, JSONObject>>()
            val readyEvent = CountDownLatch(1)
            client.connect { name, payload ->
                events += name to payload
                if (name == "gateway.ready") readyEvent.countDown()
            }

            val login = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/auth/password-login", login.path)
            assertEquals("POST", login.method)
            assertNull(login.getHeader("Authorization"))
            val body = JSONObject(login.body.readUtf8())
            assertEquals("basic", body.getString("provider"))
            assertEquals("alice", body.getString("username"))
            assertEquals("secret-pass", body.getString("password"))
            assertEquals("", body.getString("next"))

            val ticket = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/api/auth/ws-ticket", ticket.path)
            assertEquals("hermes_session_at=sess-1", ticket.getHeader("Cookie"))

            val upgrade = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/api/ws", upgrade.requestUrl?.encodedPath)
            assertEquals("ticket-1", upgrade.requestUrl?.queryParameter("ticket"))

            assertTrue(readyEvent.await(5, TimeUnit.SECONDS))
            assertTrue(client.isConnected)
            val ready = events.first { it.first == "gateway.ready" }.second
            assertEquals("gateway.ready", ready.getString("type"))
            assertEquals("gw-1", ready.getString("session_id"))
            assertEquals(1, ready.getInt("seq"))
            assertTrue(ready.getJSONObject("payload").getBoolean("session_authority"))
            client.close()
            assertFalse(client.isConnected)
        }
    }

    @Test
    fun rpcCorrelatesOutOfOrderResponses() {
        MockWebServer().use { server ->
            val ids = HashMap<String, String>()
            val both = CountDownLatch(2)
            server.enqueue(
                readySocket(
                    onFrame = { socket, frame ->
                        val method = frame.optString("method")
                        if (method.isNotEmpty()) {
                            synchronized(ids) {
                                ids[method] = frame.getString("id")
                                both.countDown()
                                if (both.count == 0L) {
                                    // Deliberately answer the second request first.
                                    socket.send(
                                        JSONObject()
                                            .put("jsonrpc", "2.0")
                                            .put("id", ids.getValue("second.method"))
                                            .put("result", JSONObject().put("value", "second"))
                                            .toString(),
                                    )
                                    socket.send(
                                        JSONObject()
                                            .put("jsonrpc", "2.0")
                                            .put("id", ids.getValue("first.method"))
                                            .put("result", JSONObject().put("value", "first"))
                                            .toString(),
                                    )
                                }
                            }
                        }
                    },
                ),
            )
            val client = DashboardClient(server.url("/hermes").toString())
            client.connect { _, _ -> }

            val first = AtomicReference<JSONObject>()
            val second = AtomicReference<JSONObject>()
            val failures = AtomicReference<Throwable>()
            val done = CountDownLatch(2)
            thread {
                try {
                    first.set(client.rpc("first.method"))
                } catch (error: Throwable) {
                    failures.compareAndSet(null, error)
                } finally {
                    done.countDown()
                }
            }
            thread {
                try {
                    second.set(client.rpc("second.method"))
                } catch (error: Throwable) {
                    failures.compareAndSet(null, error)
                } finally {
                    done.countDown()
                }
            }
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertNull(failures.get())
            assertEquals("first", first.get().getString("value"))
            assertEquals("second", second.get().getString("value"))
            client.close()
        }
    }

    @Test
    fun rpcInjectsProfileOnlyForProfileScopedMethods() {
        MockWebServer().use { server ->
            val frames = CopyOnWriteArrayList<JSONObject>()
            server.enqueue(
                readySocket(
                    onFrame = { socket, frame ->
                        val method = frame.optString("method")
                        if (method == "session.list" || method == "gateway.ping") {
                            frames += frame
                            socket.send(
                                JSONObject()
                                    .put("jsonrpc", "2.0")
                                    .put("id", frame.getString("id"))
                                    .put("result", JSONObject().put("ok", true))
                                    .toString(),
                            )
                        }
                    },
                ),
            )
            val client = DashboardClient(server.url("/hermes").toString(), profile = "team-a")
            client.connect { _, _ -> }

            client.rpc("session.list")
            client.rpc("gateway.ping")
            assertEquals("team-a", frames[0].getJSONObject("params").getString("profile"))
            assertFalse(frames[1].getJSONObject("params").has("profile"))
            client.close()
        }
    }

    @Test
    fun disconnectFailsPendingRpcAndReportsConnectionClosed() {
        MockWebServer().use { server ->
            server.enqueue(
                readySocket(
                    onFrame = { socket, frame ->
                        if (frame.optString("method") == "slow.call") {
                            socket.cancel()
                        }
                    },
                ),
            )
            val client = DashboardClient(server.url("/hermes").toString())
            val closed = AtomicReference<JSONObject>()
            val closedEvent = CountDownLatch(1)
            client.connect { name, payload ->
                if (name == "connection.closed") {
                    closed.set(payload)
                    closedEvent.countDown()
                }
            }

            val failure = AtomicReference<Throwable>()
            val finished = CountDownLatch(1)
            thread {
                try {
                    client.rpc("slow.call")
                } catch (error: Throwable) {
                    failure.set(error)
                } finally {
                    finished.countDown()
                }
            }

            assertTrue(closedEvent.await(10, TimeUnit.SECONDS))
            assertTrue(finished.await(10, TimeUnit.SECONDS))
            assertTrue(failure.get() is DashboardDisconnectedException)
            assertTrue(closed.get().has("code"))
            assertFalse(client.isConnected)
            assertThrows(DashboardDisconnectedException::class.java) {
                client.rpc("after.close")
            }
            client.close()
        }
    }

    @Test
    fun requestPreservesPrefixAndOnlyScopesManagementPaths() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("{}"))
            val client = DashboardClient(server.url("/hermes").toString(), profile = "team-a")

            client.request("GET", "api/status")
            val status = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/api/status", status.requestUrl?.encodedPath)
            assertEquals("team-a", status.requestUrl?.queryParameter("profile"))

            client.request("GET", "/files/report.json")
            val file = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/files/report.json", file.requestUrl?.encodedPath)
            assertNull(file.requestUrl?.queryParameter("profile"))

            client.request("GET", "/api/sessions?profile=explicit")
            val explicit = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/api/sessions", explicit.requestUrl?.encodedPath)
            assertEquals("explicit", explicit.requestUrl?.queryParameter("profile"))
            client.close()
        }
    }

    @Test
    fun invalidBaseAndPathsAreRejectedBeforeNetwork() {
        assertThrows(IllegalArgumentException::class.java) {
            DashboardClient("http://example.com")
        }
        assertThrows(IllegalArgumentException::class.java) {
            DashboardClient("https://user:pw@example.com")
        }
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/hermes").toString())
            val badPaths = listOf(
                "https://evil.example/api/status",
                "//evil.example/api/status",
                "/api/../status",
                "/api/%2e%2e/status",
                "/api/status#fragment",
                "/api\\status",
            )
            for (path in badPaths) {
                assertThrows(path, IllegalArgumentException::class.java) {
                    client.request("GET", path)
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                client.request("TRACE", "/api/status")
            }
            assertEquals(0, server.requestCount)
            client.close()
        }
    }

    @Test
    fun redirectsAreNotFollowedAndDoNotForwardCredentials() {
        MockWebServer().use { target ->
            MockWebServer().use { source ->
                source.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", target.url("/api/status").toString()),
                )
                val client = DashboardClient(source.url("/hermes").toString(), token = "test-token")
                val error = assertThrows(DashboardHttpException::class.java) {
                    client.request("GET", "/api/status")
                }
                assertEquals(302, error.statusCode)
                assertEquals(1, source.requestCount)
                assertEquals(0, target.requestCount)
                assertEquals("Bearer test-token", source.takeRequest().getHeader("Authorization"))
                client.close()
            }
        }
    }

    @Test
    fun bearerRestsAndSocketUpgradeWithoutTicketMinting() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            server.enqueue(readySocket())
            val client = DashboardClient(server.url("/hermes").toString(), token = "test-token")

            client.request("GET", "/api/status")
            val rest = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("Bearer test-token", rest.getHeader("Authorization"))

            client.connect { _, _ -> }
            val upgrade = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/hermes/api/ws", upgrade.requestUrl?.encodedPath)
            assertEquals("test-token", upgrade.requestUrl?.queryParameter("token"))
            assertEquals("Bearer test-token", upgrade.getHeader("Authorization"))
            assertTrue(client.isConnected)
            client.close()
        }
    }

    @Test
    fun cronRoutesReceiveTheSelectedProfileForAllMutationMethods() {
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/hermes").toString(), token = "test-token", profile = "work")
            for ((method, path) in listOf(
                "GET" to "api/cron/jobs",
                "PUT" to "api/cron/jobs/daily",
                "GET" to "api/cron/jobs/daily/runs?limit=20",
            )) {
                server.enqueue(MockResponse().setBody("""{"jobs":[],"runs":[]}"""))
                client.request(method, path)
                val request = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals(method, request.method)
                assertEquals("work", request.requestUrl?.queryParameter("profile"))
            }
            client.close()
        }
    }

    @Test
    fun approvalServerRequestIsForwardedAndOtherMethodsAreRejectedImmediately() {
        MockWebServer().use { server ->
            val serverSocket = AtomicReference<WebSocket>()
            val approvalAnswered = CountDownLatch(1)
            val unknownRejected = CountDownLatch(1)
            server.enqueue(
                readySocket(
                    onFrame = { _, frame ->
                        if (frame.has("result") &&
                            frame.optJSONObject("result")?.optString("choice") == "once"
                        ) {
                            approvalAnswered.countDown()
                        }
                        if (frame.optJSONObject("error")?.optInt("code") == -32601) {
                            unknownRejected.countDown()
                        }
                    },
                    onOpened = { socket -> serverSocket.set(socket) },
                ),
            )
            val client = DashboardClient(server.url("/hermes").toString())
            val requests = CopyOnWriteArrayList<JSONObject>()
            val approvalSeen = CountDownLatch(1)
            client.connect { name, payload ->
                if (name == "server.request" && payload.optString("method") == "approval") {
                    requests += payload
                    approvalSeen.countDown()
                    client.respond(payload.getString("id"), JSONObject().put("choice", "once"))
                }
            }

            serverSocket.get().send(
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", "srq-approval")
                    .put("method", "approval")
                    .put(
                        "params",
                        JSONObject()
                            .put("session_id", "s1")
                            .put("request_id", "req-1")
                            .put("command", "rm -rf build"),
                    )
                    .toString(),
            )
            assertTrue(approvalSeen.await(5, TimeUnit.SECONDS))
            assertEquals("srq-approval", requests.single().getString("id"))
            assertEquals("approval", requests.single().getString("method"))
            assertTrue(approvalAnswered.await(5, TimeUnit.SECONDS))

            serverSocket.get().send(
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", "srq-unknown")
                    .put("method", "clarify")
                    .put("params", JSONObject().put("session_id", "s1"))
                    .toString(),
            )
            assertTrue(unknownRejected.await(5, TimeUnit.SECONDS))
            client.close()
        }
    }

    @Test
    fun resumeReplayForwardsApprovalsAndRejectsUnsupportedInboundRequests() {
        MockWebServer().use { server ->
            val replaySeen = CountDownLatch(1)
            val clarifyRejected = CountDownLatch(1)
            server.enqueue(
                readySocket(
                    onFrame = { socket, frame ->
                        if (frame.optString("method") == "session.resume") {
                            val reply = JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", frame.getString("id"))
                                .put(
                                    "result",
                                    JSONObject()
                                        .put("session_id", "s1")
                                        .put(
                                            "open_requests",
                                            JSONArray().put(
                                                JSONObject()
                                                    .put("id", "srq-replay")
                                                    .put("method", "approval")
                                                    .put(
                                                        "params",
                                                        JSONObject()
                                                            .put("session_id", "s1")
                                                            .put("command", "ls"),
                                                    ),
                                            ),
                                        )
                                        .put(
                                            "inflight",
                                            JSONArray().put(
                                                JSONObject()
                                                    .put("id", "srq-clarify")
                                                    .put("method", "clarify")
                                                    .put("params", JSONObject()),
                                            ),
                                        ),
                                )
                            socket.send(reply.toString())
                        }
                        if (frame.optJSONObject("error")?.optInt("code") == -32601) {
                            clarifyRejected.countDown()
                        }
                    },
                ),
            )
            val client = DashboardClient(server.url("/hermes").toString())
            val seen = CopyOnWriteArrayList<JSONObject>()
            client.connect { name, payload ->
                if (name == "server.request" && payload.optString("method") == "approval" &&
                    payload.opt("replayed") == true
                ) {
                    seen += payload
                    replaySeen.countDown()
                }
            }

            val result = client.rpc("session.resume", JSONObject().put("session_id", "s1"))
            assertEquals("s1", result.getString("session_id"))
            assertTrue(replaySeen.await(5, TimeUnit.SECONDS))
            assertEquals("srq-replay", seen.single().getString("id"))
            assertEquals("approval", seen.single().getString("method"))
            assertTrue(clarifyRejected.await(5, TimeUnit.SECONDS))
            client.close()
        }
    }

    @Test
    fun durableCookiesRespectHostAndPathMatching() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("{}"))
            val expiry = System.currentTimeMillis() + 3_600_000L
            val matching = cookieJson("hermes_session_at", "kept", server.url("/hermes").host, "/hermes", expiry)
            val wrongPath = cookieJson("hermes_session_at", "wrong-path", "localhost", "/other", expiry)
            val wrongHost = cookieJson("hermes_session_at", "wrong-host", "evil.example", "/", expiry)

            val kept = DashboardClient(server.url("/hermes").toString(), cookies = matching)
            kept.request("GET", "/api/status")
            assertEquals("hermes_session_at=kept", server.takeRequest().getHeader("Cookie"))
            kept.close()

            val pathClient = DashboardClient(server.url("/hermes").toString(), cookies = wrongPath)
            pathClient.request("GET", "/api/status")
            assertNull(server.takeRequest().getHeader("Cookie"))
            pathClient.close()

            val hostClient = DashboardClient(server.url("/hermes").toString(), cookies = wrongHost)
            hostClient.request("GET", "/api/status")
            assertNull(server.takeRequest().getHeader("Cookie"))
            hostClient.close()
        }
    }

    // ── Fixtures ─────────────────────────────────────────────────────────

    private fun cookieJson(
        name: String,
        value: String,
        domain: String,
        path: String,
        expiresAt: Long,
    ): String =
        JSONObject()
            .put(
                "cookies",
                JSONArray().put(
                    JSONObject()
                        .put("name", name)
                        .put("value", value)
                        .put("domain", domain)
                        .put("path", path)
                        .put("expiresAt", expiresAt)
                        .put("secure", false)
                        .put("httpOnly", true)
                        .put("hostOnly", true),
                ),
            )
            .toString()

    private fun readySocket(
        onFrame: (WebSocket, JSONObject) -> Unit = { _, _ -> },
        onOpened: (WebSocket) -> Unit = {},
    ): MockResponse =
        MockResponse().withWebSocketUpgrade(
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                    onOpened(webSocket)
                    webSocket.send(
                        JSONObject()
                            .put("jsonrpc", "2.0")
                            .put("method", "event")
                            .put(
                                "params",
                                JSONObject()
                                    .put("type", "gateway.ready")
                                    .put("session_id", "gw-1")
                                    .put("seq", 1)
                                    .put("payload", JSONObject().put("session_authority", true)),
                            )
                            .toString(),
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = JSONObject(text)
                    if (frame.optString("method") == "client.capabilities") {
                        webSocket.send(
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", frame.getString("id"))
                                .put("result", JSONObject().put("server_requests", true))
                                .toString(),
                        )
                    } else {
                        onFrame(webSocket, frame)
                    }
                }
            },
        )
}
