package com.xiaoxing.app.hermes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class HermesApiTest {

    @Test
    fun normalizedBaseAcceptsHttpsAndLiteralLoopback() {
        assertEquals(
            "https://example.com/api",
            HermesApi.normalizedBase("https://Example.COM/api/"),
        )
        assertEquals(
            "https://example.com:8443/gw",
            HermesApi.normalizedBase("  https://example.com:8443/gw//  "),
        )
        assertEquals("https://example.com", HermesApi.normalizedBase("https://example.com/"))
        assertEquals(
            "http://127.0.0.1:8642",
            HermesApi.normalizedBase("http://127.0.0.1:8642"),
        )
        assertEquals(
            "http://localhost:8642/api",
            HermesApi.normalizedBase("http://localhost:8642/api/"),
        )
        assertEquals("http://[::1]:8642", HermesApi.normalizedBase("http://[::1]:8642"))
    }

    @Test
    fun normalizedBaseRejectsUnsafeAddresses() {
        val rejected = listOf(
            "",
            "   ",
            "not a url",
            "ftp://example.com",
            "http://example.com",
            "http://localhost.evil.com",
            "http://127.0.0.1.evil.com",
            "http://[::2]:8642",
            "https://user:" + "x" + "@example.com",
            "https://@example.com",
            "https://example.com?x=1",
            "https://example.com/#fragment",
            "https://example.com:99999",
            "https:///nohost",
            "//example.com",
            "https://example.com/\\evil",
        )
        for (value in rejected) {
            assertThrows(value, IllegalArgumentException::class.java) {
                HermesApi.normalizedBase(value)
            }
        }
    }

    @Test
    fun segmentEncodesOnePathSegment() {
        assertEquals("hello%20world", HermesApi.segment("hello world"))
        assertEquals("a%2Fb", HermesApi.segment("a/b"))
        assertEquals("caf%C3%A9", HermesApi.segment("café"))
        assertEquals("a~b", HermesApi.segment("a~b"))
        assertEquals("run_%2B1", HermesApi.segment("run_+1"))
        assertEquals("", HermesApi.segment(""))
        for (value in listOf(
            ".",
            "..",
            "%2e",
            "%2E%2E",
            "../x",
            "a/../b",
            "..%2F..",
            "a\\..\\b",
            "%2e%2e%2f",
        )) {
            assertThrows(value, IllegalArgumentException::class.java) {
                HermesApi.segment(value)
            }
        }
    }

    @Test
    fun requestPreservesBasePathPrefixAndArrayEnvelopes() {
        Fixture { request ->
            when (request.path) {
                "/gw/v1/models" -> Fixture.Response(
                    body = """{"object":"list","data":[{"id":"hermes-agent"},{"id":"alias"}]}""",
                )
                "/gw/api/jobs" -> Fixture.Response(
                    body = """{"jobs":[{"id":"job_1","name":"daily"}]}""",
                )
                "/gw/v1/skills" -> Fixture.Response(
                    body = """{"object":"list","data":[{"name":"deploy"}]}""",
                )
                "/gw/list" -> Fixture.Response(body = """[{"id":1},{"id":2}]""")
                else -> Fixture.Response(status = 404, body = """{"error":{"message":"nope"}}""")
            }
        }.use { fixture ->
            val api = HermesApi("${fixture.baseUrl}/gw", "token")
            try {
                assertEquals(2, api.array("/v1/models", "data").length())
                assertEquals("job_1", api.array("/api/jobs", "jobs").getJSONObject(0).getString("id"))
                // A stale key still finds the gateway's single `data` envelope.
                assertEquals(1, api.array("/v1/skills", "missing").length())
                assertEquals(2, api.request("GET", "/list").getJSONArray("items").length())

                assertEquals(
                    listOf("/gw/v1/models", "/gw/api/jobs", "/gw/v1/skills", "/gw/list"),
                    fixture.requests.map { it.path },
                )
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun requestSendsAuthBodyAndIdempotencyHeaders() {
        Fixture {
            Fixture.Response(body = """{"run_id":"run_1","status":"queued","replayed":false}""")
        }.use { fixture ->
            val api = HermesApi(fixture.baseUrl, " secret-token ")
            try {
                val result = api.request(
                    "POST",
                    "/v1/runs",
                    JSONObject().put("input", "hello"),
                    "idem-1",
                )
                assertEquals("run_1", result.getString("run_id"))

                val sent = fixture.requests.single()
                assertEquals("POST", sent.method)
                assertEquals("/v1/runs", sent.path)
                assertEquals("Bearer secret-token", sent.headers["authorization"])
                assertEquals("idem-1", sent.headers["idempotency-key"])
                assertTrue(sent.headers["content-type"]!!.startsWith("application/json"))
                assertEquals("hello", JSONObject(sent.body).getString("input"))

                api.request("GET", "/v1/models")
                val get = fixture.requests[1]
                assertNull(get.headers["idempotency-key"])
                assertEquals("", get.body)
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun requestWithHeadersDoesNotAddBearerAndRejectsUnapprovedHeaders() {
        Fixture { Fixture.Response(body = """{"content":[{"type":"text","text":"OK"}]}""") }
            .use { fixture ->
                val api = HermesApi(fixture.baseUrl, "")
                try {
                    val body = JSONObject().put("model", "demo").put("max_tokens", 16)
                    assertEquals(1, api.requestWithHeaders("POST", "/messages", body,
                        mapOf("x-api-key" to "api-secret", "anthropic-version" to "2023-06-01"))
                        .getJSONArray("content").length())
                    val sent = fixture.requests.single()
                    assertEquals("api-secret", sent.headers["x-api-key"])
                    assertEquals("2023-06-01", sent.headers["anthropic-version"])
                    assertNull(sent.headers["authorization"])
                    assertThrows(IllegalArgumentException::class.java) {
                        api.requestWithHeaders("GET", "/", JSONObject(), mapOf("Authorization" to "Bearer token"))
                    }
                } finally {
                    api.close()
                }
            }
    }

    @Test
    fun invalidRequestsAreRejectedBeforeNetwork() {
        Fixture { Fixture.Response() }.use { fixture ->
            val api = HermesApi(fixture.baseUrl, "token")
            try {
                assertThrows(IllegalArgumentException::class.java) {
                    api.request("TRACE", "/v1/runs")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.request("GET", "v1/models")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.request("GET", "/v1/models#fragment")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.request("GET", "/v1/models\r\nInjected: yes")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.request("POST", "/v1/runs", JSONObject(), "bad key")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.request("POST", "/v1/runs", JSONObject(), "")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.stream("   ") { _, _ -> }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    api.stream("run_1", lastSeq = -2) { _, _ -> }
                }
                assertTrue(fixture.requests.isEmpty())
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun redirectsAreNotFollowed() {
        var targetHits = 0
        Fixture { request ->
            when (request.path) {
                "/gw/redirect" -> Fixture.Response(
                    status = 302,
                    headers = mapOf("Location" to "/gw/target"),
                )
                "/gw/target" -> {
                    targetHits += 1
                    Fixture.Response()
                }
                else -> Fixture.Response(status = 404)
            }
        }.use { fixture ->
            val api = HermesApi("${fixture.baseUrl}/gw", "token")
            try {
                val error = assertThrows(HermesApiException::class.java) {
                    api.request("GET", "/redirect")
                }
                assertEquals(302, error.statusCode)
                assertEquals("HTTP 302", error.message)
                assertEquals(0, targetHits)
                assertEquals(listOf("/gw/redirect"), fixture.requests.map { it.path })
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun httpErrorsExposeOnlyStatusCode() {
        Fixture {
            Fixture.Response(
                status = 500,
                body = """{"error":{"message":"secret-response-body","code":"boom"}}""",
            )
        }.use { fixture ->
            val api = HermesApi(fixture.baseUrl, "secret-token")
            try {
                val error = assertThrows(HermesApiException::class.java) {
                    api.request("GET", "/v1/models")
                }
                assertEquals(500, error.statusCode)
                assertEquals("HTTP 500", error.message)
                assertFalse(error.message!!.contains("secret"))
                assertFalse(error.message!!.contains("secret-token"))

                val streamError = assertThrows(HermesApiException::class.java) {
                    api.stream("run_1") { _, _ -> }
                }
                assertEquals(500, streamError.statusCode)
                assertEquals("HTTP 500", streamError.message)
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun requestRequiresJsonAndStreamRequiresEventStream() {
        Fixture {
            Fixture.Response(
                body = """{"ok":true}""",
                headers = mapOf("Content-Type" to "text/html"),
            )
        }.use { fixture ->
            val api = HermesApi(fixture.baseUrl, "token")
            try {
                val error = assertThrows(IOException::class.java) {
                    api.request("GET", "/v1/models")
                }
                assertFalse(error.message!!.contains("ok"))
            } finally {
                api.close()
            }
        }

        Fixture {
            Fixture.Response(
                body = """{"status":"ok"}""",
                headers = mapOf("Content-Type" to "application/json"),
            )
        }.use { fixture ->
            val api = HermesApi(fixture.baseUrl, "token")
            try {
                assertThrows(IOException::class.java) {
                    api.stream("run_1") { _, _ -> }
                }
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun closeCancelsOnlyThisClient() {
        Fixture { Fixture.Response(body = """{"ok":true}""") }.use { fixture ->
            val first = HermesApi(fixture.baseUrl, "token")
            val second = HermesApi(fixture.baseUrl, "token")
            try {
                assertTrue(first.request("GET", "/one").getBoolean("ok"))
                first.close()
                assertThrows(IOException::class.java) { first.request("GET", "/one") }
                assertTrue(second.request("GET", "/two").getBoolean("ok"))
            } finally {
                first.close()
                second.close()
            }
        }
    }

    @Test
    fun sseParserHandlesCommentsMultilineDataAndEof() {
        val input = buildString {
            append(": open\r\n")
            append("event: run.started\r\n")
            append("data: {\"event\":\"run.started\",\r\n")
            append("data: \"run_id\":\"run_1\"}\r\n")
            append("\r\n")
            append("id: 7\r\n")
            append("data: first\r\n")
            append("data: second\r\n")
            append("\r\n")
            append("data: eof-without-blank\r\n")
        }
        val frames = ArrayList<SseFrame>()
        readSse(BufferedReader(StringReader(input))) { frames.add(it) }

        assertEquals(3, frames.size)
        assertEquals("run.started", frames[0].event)
        assertEquals("{\"event\":\"run.started\",\n\"run_id\":\"run_1\"}", frames[0].data)
        assertEquals("", frames[0].id)
        assertEquals("", frames[1].event)
        assertEquals("first\nsecond", frames[1].data)
        assertEquals("7", frames[1].id)
        assertEquals("", frames[2].event)
        assertEquals("eof-without-blank", frames[2].data)
        assertEquals("7", frames[2].id)

        val companionFrames = ArrayList<SseFrame>()
        HermesApi.readSse(BufferedReader(StringReader("event: done\ndata: {}\n\n"))) {
            companionFrames.add(it)
        }
        assertEquals(1, companionFrames.size)
        assertEquals("done", companionFrames[0].event)
        assertEquals("{}", companionFrames[0].data)
    }

    @Test
    fun sseParserRejectsOversizedInput() {
        val oversizedLine = "data: " + "x".repeat(1_100_000)
        assertThrows(IOException::class.java) {
            readSse(BufferedReader(StringReader(oversizedLine))) { }
        }
    }

    @Test
    fun streamSupportsRunEventRepresentation() {
        val body = buildString {
            append(": open\n\n")
            append("id: 1\nevent: run.started\ndata: {\"run_id\":\"run_1\",\"seq\":1}\n\n")
            append(": keepalive\n\n")
            append("id: 2\ndata: {\"event\":\"message.delta\",\n")
            append("data: \"delta\":\"hi\"}\n\n")
            append("id: 3\nevent: done\ndata: {}\n\n")
        }
        val seen = ArrayList<Pair<String, JSONObject>>()
        Fixture {
            Fixture.Response(
                body = body,
                headers = mapOf("Content-Type" to "text/event-stream"),
            )
        }.use { fixture ->
            val api = HermesApi("${fixture.baseUrl}/gw", "token")
            try {
                api.stream("run 1") { name, payload -> seen.add(name to payload) }
            } finally {
                api.close()
            }

            assertEquals(listOf("run.started", "message.delta", "done"), seen.map { it.first })
            assertEquals("run_1", seen[0].second.getString("run_id"))
            assertEquals(1L, seen[0].second.getLong("seq"))
            assertEquals("hi", seen[1].second.getString("delta"))
            assertEquals(2L, seen[1].second.getLong("seq"))
            assertEquals(3L, seen[2].second.getLong("seq"))

            val sent = fixture.requests.single()
            assertEquals("/gw/v1/runs/run%201/events", sent.path)
            assertEquals("text/event-stream", sent.headers["accept"])
            assertEquals("Bearer token", sent.headers["authorization"])
            assertNull(sent.headers["idempotency-key"])
            assertNull(sent.headers["last-event-id"])
        }
    }

    @Test
    fun streamResumesFromLastSeqAndDropsReplayedFrames() {
        val body = buildString {
            append("id: 1\nevent: run.started\ndata: {\"run_id\":\"run_1\"}\n\n")
            append("id: 2\ndata: {\"event\":\"message.delta\",\"delta\":\"hi\"}\n\n")
            append("id: 3\nevent: done\ndata: {}\n\n")
        }
        val seen = ArrayList<Pair<String, JSONObject>>()
        Fixture {
            Fixture.Response(
                body = body,
                headers = mapOf("Content-Type" to "text/event-stream"),
            )
        }.use { fixture ->
            val api = HermesApi(fixture.baseUrl, "token")
            try {
                api.stream("run_1", lastSeq = 2) { name, payload -> seen.add(name to payload) }
            } finally {
                api.close()
            }

            assertEquals(listOf("done"), seen.map { it.first })
            assertEquals(3L, seen.single().second.getLong("seq"))
            assertEquals("2", fixture.requests.single().headers["last-event-id"])
        }
    }

    private class Fixture(
        private val respond: (Request) -> Response,
    ) : Closeable {

        data class Request(
            val method: String,
            val path: String,
            val headers: Map<String, String>,
            val body: String,
        )

        data class Response(
            val status: Int = 200,
            val body: String = "{}",
            val headers: Map<String, String> = mapOf("Content-Type" to "application/json"),
        )

        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val baseUrl: String get() = "http://127.0.0.1:$port"
        val requests = CopyOnWriteArrayList<Request>()

        @Volatile
        private var running = true

        private val worker = thread(start = true, isDaemon = true, name = "hermes-api-fixture") {
            while (running) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    serve(socket)
                } catch (_: IOException) {
                    // Client disconnected (close tests); keep serving until fixture.close().
                } finally {
                    runCatching { socket.close() }
                }
            }
        }

        override fun close() {
            running = false
            runCatching { server.close() }
            worker.join(2_000)
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 5_000
            val input = socket.getInputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val count = input.read(bodyBytes, read, length - read)
                if (count < 0) break
                read += count
            }
            val request = Request(
                method = parts.getOrElse(0) { "" },
                path = parts.getOrElse(1) { "" },
                headers = headers,
                body = String(bodyBytes, 0, read, Charsets.UTF_8),
            )
            requests.add(request)

            val response = try {
                respond(request)
            } catch (_: Throwable) {
                Response(status = 500, body = """{"error":{"message":"fixture failure"}}""")
            }
            val responseBytes = response.body.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("HTTP/1.1 ").append(response.status).append(" Fixture\r\n")
                append("Content-Length: ").append(responseBytes.size).append("\r\n")
                append("Connection: close\r\n")
                for ((name, value) in response.headers) {
                    append(name).append(": ").append(value).append("\r\n")
                }
                append("\r\n")
            }
            val output = socket.getOutputStream()
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.write(responseBytes)
            output.flush()
        }

        private fun readLine(input: InputStream): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) {
                    return if (bytes.size() == 0) null else bytes.toString(Charsets.UTF_8.name())
                }
                if (next == '\n'.code) break
                if (next != '\r'.code) bytes.write(next)
            }
            return bytes.toString(Charsets.UTF_8.name())
        }
    }
}
