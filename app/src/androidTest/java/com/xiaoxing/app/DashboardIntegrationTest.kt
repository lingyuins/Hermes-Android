package com.xiaoxing.app

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import com.xiaoxing.app.hermes.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real Android ViewModel + Keystore + file cache, isolated contract HTTP/WebSocket peer. */
class DashboardIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
    private fun await(block: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (!block() && System.nanoTime() < end) Thread.sleep(20)
        assertTrue("Timed out waiting for observable state", block())
    }
    private fun idle(vm: HermesViewModel) = await { !vm.state.value.busy }

    @Test fun dashboardCronEditsAndHistoryFollowTheSelectedProfileAndRetainFailedDrafts() {
            val peer = DashboardFixture()
            val server = peer.server
            val vm = main { HermesViewModel(instrumentation.targetContext.applicationContext as Application) }
            val root = "/p/mobile/api/cron/jobs"
            val listPath = "$root?profile=default"
            val jobPath = "$root/daily?profile=default"
            val job = """{"id":"daily","name":"日报","enabled":true,"schedule":{"kind":"interval","minutes":90},"prompt":"整理"}"""
            fun listing(row: String) = MockResponse().setBody("[$row]")
            val base = peer.url
            main { vm.saveEnvironment(null, "jobs-dashboard", base, "test-token", false, ConnectionProtocol.DASHBOARD) }
            val environment = vm.state.value.active!!.id
            try {
                main { vm.connect() }
                await { !vm.state.value.busy && (vm.state.value.connected || vm.state.value.error != null) }
                assertTrue(vm.state.value.error.orEmpty(), vm.state.value.connected)
                fun enqueue(response: MockResponse) {
                    response.setHeader("Content-Type", "application/json")
                    peer.cronResponses.add(response)
                }
                fun takeRequest(): RecordedRequest? = peer.cronRequests.poll(2, TimeUnit.SECONDS)

                enqueue(listing(job))
                main { vm.discover("jobs") }
                idle(vm)
                val listRequest = checkNotNull(takeRequest())
                assertEquals("GET", listRequest.method)
                assertEquals(listPath, listRequest.path)
                assertTrue(vm.state.value.error.orEmpty(), vm.state.value.jobs.isNotEmpty())
                val original = vm.state.value.jobs.single()
                assertEquals("every 90m", original.schedule)
                val draft = original.copy(name = "周报", schedule = "0 9 * * 1")
                enqueue(MockResponse().setResponseCode(400))
                main { vm.editJob(draft); vm.updateJob() }
                idle(vm)
                assertNotNull(vm.state.value.error)
                assertEquals(draft, vm.state.value.editingJob)
                val rejected = takeRequest()!!
                assertEquals(jobPath, rejected.path)
                assertEquals("PUT", rejected.method)
                val body = JSONObject(rejected.body.readUtf8())
                val update = body.getJSONObject("updates")
                assertEquals("周报", update.getString("name"))
                assertEquals("0 9 * * 1", update.getString("schedule"))
                assertFalse(update.has("prompt"))

                val updated = """{"id":"daily","name":"周报","schedule":{"kind":"cron","expr":"0 9 * * 1"},"prompt":"整理"}"""
                enqueue(MockResponse().setBody(updated))
                enqueue(listing(updated))
                main { vm.updateJob() }
                idle(vm)
                assertNull(vm.state.value.error)
                assertNull(vm.state.value.editingJob)
                assertEquals("周报", vm.state.value.jobs.single().name)
                assertEquals(jobPath, takeRequest()?.path)
                assertEquals(listPath, takeRequest()?.path)

                val history = """{"runs":[{"started_at":1797210000,"preview":"已整理"}]}"""
                enqueue(MockResponse().setBody(history))
                main { vm.loadJobHistory(original.id) }
                idle(vm)
                val historyPath = "$root/daily/runs?limit=20&profile=default"
                assertEquals(historyPath, takeRequest()?.path)
                assertEquals("已整理", vm.state.value.jobHistory.single().result)
                main { vm.editJob(draft); vm.select(null) }
                assertNull(vm.state.value.editingJob)
                assertTrue(vm.state.value.jobHistory.isEmpty())
            } finally {
                main { vm.remove(environment) }
                peer.close()
            }
    }
    @Test fun missingDefaultStillAllowsSelectingAnAccessibleProfile() {
        DashboardFixture().use { peer ->
            peer.workOnly = true
            val vm = main { HermesViewModel(instrumentation.targetContext.applicationContext as Application) }
            main { vm.saveEnvironment(null, "work-only", peer.url, "test-token", false, ConnectionProtocol.DASHBOARD) }
            val id = vm.state.value.active!!.id
            try {
                main { vm.connect() }
                idle(vm)
                assertFalse(vm.state.value.connected)
                assertEquals(listOf("work"), vm.state.value.profiles)
                main { vm.switchProfile("work") }
                idle(vm)
                assertTrue(vm.state.value.error.orEmpty(), vm.state.value.connected)
                assertEquals("work", vm.state.value.active!!.profile)
            } finally { main { vm.remove(id) } }
        }
    }

    @Test fun dashboardChatCacheDraftAndProfileIsolation() {
        DashboardFixture().use { peer ->
            val app = instrumentation.targetContext.applicationContext as Application
            val vm = main { HermesViewModel(app) }
            val name = "dashboard-${UUID.randomUUID()}"
            var restored: HermesViewModel? = null
            try {
                main { vm.saveEnvironment(null, name, peer.url, "test-token", false, ConnectionProtocol.DASHBOARD) }
                idle(vm)
                main { vm.connect() }
                idle(vm)
                if (vm.state.value.error != null) fail("connect: " + vm.state.value.error + " active=" + vm.state.value.active + " base=" + peer.url)
                assertTrue(vm.state.value.error.orEmpty(), vm.state.value.connected)
                main { vm.newSession() }; idle(vm)
                assertEquals("stored-default", vm.state.value.sessionId)
                assertEquals("runtime-default", vm.state.value.runtimeSessionId)
                main { vm.send("hello") }; idle(vm)
                assertEquals(1, peer.admissions.get())
                assertFalse(vm.state.value.pending)
                peer.event("message.start", 1, JSONObject().put("turn_id", "turn-1"))
                peer.event("message.delta", 2, JSONObject().put("text", "你好").put("turn_id", "turn-1").put("segment", 0).put("offset", 0))
                await { vm.state.value.output == "你好" }
                peer.event("message.delta", 2, JSONObject().put("text", "重复"))
                peer.event("message.delta", 99, JSONObject().put("text", "别的环境"), "other-session")
                peer.complete = true
                peer.event("message.complete", 3, JSONObject().put("text", "你好世界"))
                await { vm.state.value.messages.any { it.id == "2" && it.body == "你好世界" } }

                // default profile: draft + cached history under sessionId stored-default
                main { vm.setDraft("default 私人草稿") }
                // switch to work: draft isolated (empty), no messages for work's (empty) session
                main { vm.switchProfile("work") }
                await { !vm.state.value.busy && vm.state.value.profiles.isNotEmpty() }
                assertEquals("work", vm.state.value.active!!.profile)
                assertEquals("", vm.state.value.draft)
                assertTrue(vm.state.value.messages.isEmpty())
                // work profile keeps its own draft, still no messages
                main { vm.setDraft("work 私人草稿") }
                assertEquals("work 私人草稿", vm.state.value.draft)
                assertTrue(vm.state.value.messages.isEmpty())
                // switch back to default: its draft and history are restored
                main { vm.switchProfile("default") }
                await { !vm.state.value.busy && vm.state.value.profiles.isNotEmpty() }
                assertEquals("default", vm.state.value.active!!.profile)
                assertEquals("default 私人草稿", vm.state.value.draft)
                assertEquals("stored-default", vm.state.value.sessionId)
                assertTrue(vm.state.value.messages.isNotEmpty())
                assertEquals("你好世界", vm.state.value.messages.last().body)
                assertTrue(vm.state.value.connected)

                // re-select same environment: state restored from store
                val id = vm.state.value.active!!.id
                main { vm.select(null); vm.select(id) }
                idle(vm)
                assertEquals("stored-default", vm.state.value.sessionId)
                assertEquals("你好世界", vm.state.value.messages.last().body)

                // fresh ViewModel (process restart): default profile draft + history restored
                val second = main { HermesViewModel(app) }; restored = second
                idle(second)
                assertEquals("default 私人草稿", second.state.value.draft)
                assertEquals("你好世界", second.state.value.messages.last().body)

                // secrets and drafts never persisted to plain SharedPreferences
                val prefs = app.getSharedPreferences("hermes-environments", 0).all.toString()
                assertFalse(prefs.contains("test-token"))
                assertFalse(prefs.contains("私人草稿"))
                main { second.select(null) }
                assertEquals(1, peer.admissions.get())
            } finally {
                main {
                    restored?.select(null)
                    vm.state.value.environments.filter { it.name == name }.forEach { vm.remove(it.id) }
                    vm.select(null)
                }
            }
        }
    }

    @Test fun dashboardHistoryPagesHaveStableIdsAndPrependWithoutDuplicates() {
        DashboardFixture().use { peer ->
            peer.paged = true
            val app = instrumentation.targetContext.applicationContext as Application
            val vm = main { HermesViewModel(app) }
            val name = "paging-${UUID.randomUUID()}"
            try {
                main { vm.saveEnvironment(null, name, peer.url, "test-token", false, ConnectionProtocol.DASHBOARD) }
                idle(vm)
                android.util.Log.e("DashboardTest", "after save envs=" + vm.state.value.environments + " active=" + vm.state.value.active + " error=" + vm.state.value.error)
                main { vm.connect() }
                android.util.Log.e("DashboardTest", "after save envs=" + vm.state.value.environments + " active=" + vm.state.value.active + " error=" + vm.state.value.error)
                val store = EnvironmentStore(app)
                android.util.Log.e("DashboardTest", "store envs=" + store.environments() + " active=" + store.active())
                idle(vm)
                android.util.Log.e("DashboardTest", "active=" + vm.state.value.active + " envs=" + vm.state.value.environments + " error=" + vm.state.value.error + " busy=" + vm.state.value.busy)
                if (vm.state.value.error != null) fail("connect: " + vm.state.value.error + " active=" + vm.state.value.active + " base=" + peer.url)
                assertTrue(vm.state.value.error.orEmpty(), vm.state.value.connected)
                main { vm.openSession("stored-default") }; idle(vm)
                assertEquals("101", vm.state.value.messages.first().id)
                assertEquals("200", vm.state.value.messages.last().id)
                assertTrue(vm.state.value.hasOlderMessages)
                main { vm.olderMessages() }; idle(vm)
                assertEquals((1..200).map(Int::toString), vm.state.value.messages.map { it.id })
                assertFalse(vm.state.value.hasOlderMessages)
            } finally {
                main { vm.state.value.environments.filter { it.name == name }.forEach { vm.remove(it.id) }; vm.select(null) }
            }
        }
    }
}

private class DashboardFixture : AutoCloseable {
    val server = MockWebServer()
    val admissions = AtomicInteger()
    val cronResponses = java.util.concurrent.LinkedBlockingQueue<MockResponse>()
    val cronRequests = java.util.concurrent.LinkedBlockingQueue<RecordedRequest>()
    @Volatile var socket: WebSocket? = null
    @Volatile var complete = false
    @Volatile var workOnly = false
    @Volatile var paged = false
    @Volatile var blockModels = false
    val modelStarted = CountDownLatch(1)
    val releaseModels = CountDownLatch(1)
    val url get() = "http://127.0.0.1:" + server.port + "/p/mobile"
    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath
                if (path.startsWith("/p/mobile/api/cron/jobs")) {
                    cronRequests.offer(request)
                    return (cronResponses.poll(2, TimeUnit.SECONDS)
                        ?: MockResponse().setResponseCode(503)).setHeader("Content-Type", "application/json")
                }
                if (path.endsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        socket = webSocket
                        webSocket.send(JSONObject().put("jsonrpc", "2.0").put("method", "event")
                            .put("params", JSONObject().put("type", "gateway.ready").put("payload", JSONObject())).toString())
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (!frame.has("method")) return
                        val method = frame.getString("method")
                        val params = frame.optJSONObject("params") ?: JSONObject()
                        val profile = params.optString("profile", "default")
                        val result = when (method) {
                            "client.capabilities" -> JSONObject().put("server_requests", true)
                            "session.create", "session.resume" -> JSONObject().put("session_id", "runtime-$profile")
                                .put("stored_session_id", "stored-$profile").put("messages", JSONArray()).put("message_count", 0)
                                .put("info", JSONObject()).put("running", false)
                            "session.events.since" -> JSONObject().put("events", JSONArray()).put("latest_seq", 0)
                                .put("epoch", "epoch-1").put("truncated", false).put("open_requests", JSONArray())
                            "prompt.submit" -> { admissions.incrementAndGet(); JSONObject().put("status", "streaming") }
                            "session.interrupt" -> JSONObject().put("status", "interrupted")
                            else -> JSONObject()
                        }
                        webSocket.send(JSONObject().put("jsonrpc", "2.0").put("id", frame.get("id")).put("result", result).toString())
                    }
                })
                if (path.endsWith("/api/profiles")) return json(JSONObject().put("profiles", JSONArray()
                    .apply { if (!workOnly) put(JSONObject().put("name", "default")) }.put(JSONObject().put("name", "work"))))
                if (path.endsWith("/api/auth/ws-ticket")) return json(JSONObject().put("ticket", "fixture-ticket"))
                if (path.endsWith("/api/sessions")) return json(JSONObject().put("sessions", JSONArray().put(JSONObject().put("id", "stored-default").put("title", "fixture"))))
                if (path.endsWith("/messages")) {
                    val offset = url.queryParameter("offset")?.toInt() ?: 0
                    val rows = JSONArray()
                    if (paged) {
                        val start = if (offset == 0) 101 else 1
                        val end = if (offset == 0) 200 else 100
                        for (id in start..end) rows.put(JSONObject().put("id", id).put("role", "assistant").put("content", "message-$id"))
                    } else if (complete) {
                        rows.put(JSONObject().put("id", 1).put("role", "user").put("content", "hello"))
                        rows.put(JSONObject().put("id", 2).put("role", "assistant").put("content", "你好世界"))
                    }
                    return json(JSONObject().put("messages", rows).put("total", if (paged) 200 else rows.length())
                        .put("pagination", JSONObject().put("limit", 100).put("offset", offset).put("order", "latest")))
                }
                if (path.endsWith("/api/model/options")) {
                    if (blockModels) { modelStarted.countDown(); releaseModels.await(8, TimeUnit.SECONDS) }
                    return json(JSONObject("""{"providers":[{"slug":"fixture","authenticated":true,"models":["late-model"]}]}"""))
                }
                return json(JSONObject().put("status", "ok"))
            }
        }
        server.start()
    }
    private fun json(body: JSONObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString())
    fun event(type: String, seq: Int, payload: JSONObject, session: String = "runtime-default") {
        check(socket!!.send(JSONObject().put("jsonrpc", "2.0").put("method", "event").put("params", JSONObject()
            .put("type", type).put("session_id", session).put("seq", seq).put("payload", payload)).toString()))
    }
    override fun close() {
        releaseModels.countDown()
        socket?.let { try { it.close(1000, "done") } catch (_: Exception) {} }
        server.close()
    }
}
