package com.xiaoxing.app

import androidx.test.platform.app.InstrumentationRegistry
import com.xiaoxing.app.hermes.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID

/** Isolated HTTP contract server. This is not a real Hermes integration claim. */
class HermesConnectionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun notificationTargetsRetainTaskAndDashboardSessionIdentity() {
        val context = instrumentation.targetContext
        val task = NotificationCenter.openIntent(context, NotificationCenter.taskTarget("task/with spaces"))
        assertEquals(NotificationCenter.ACTION_OPEN, task.action)
        assertEquals("xiaoxing", task.data?.scheme)
        assertEquals(listOf("task/with spaces"), task.data?.pathSegments)
        val chat = NotificationCenter.openIntent(context, NotificationCenter.chatTarget("env", "work", "session-1"))
        assertEquals("chat", chat.data?.host)
        assertEquals(listOf("env", "work", "session-1"), chat.data?.pathSegments)
    }

    @Test fun authenticatedRunPersistsIdentityStopsAndIsolatesEnvironments() {
        val server = ContractServer()
        val app = instrumentation.targetContext.applicationContext as android.app.Application
        val vm = onMain { HermesViewModel(app) }
        val name = "test-${UUID.randomUUID()}"
        try {
            onMain { vm.saveEnvironment(null, name, "http://127.0.0.1:${server.port}/p/mobile", "test-token", false) }
            val environment = vm.state.value.active!!
            val stored = app.getSharedPreferences("hermes-environments", 0).all.toString()
            assertFalse("Token must not be in plaintext preferences", stored.contains("test-token"))
            onMain { vm.connect() }
            await { !vm.state.value.busy }
            assertTrue(vm.state.value.error.orEmpty(), vm.state.value.connected)
            onMain { vm.send("hello") }
            await { !vm.state.value.busy && vm.state.value.runId == "run-1" }
            await { vm.state.value.output == "你好" }
            val original = server.idempotencyKey
            assertTrue(original.isNotBlank())
            assertEquals(1, server.admissions.get())
            onMain { vm.stop() }
            await { !vm.state.value.busy && vm.state.value.runStatus == "cancelled" }
            assertEquals(1, server.stops.get())
            val restored = onMain { HermesViewModel(app) }
            assertEquals("run-1", restored.state.value.runId)
            assertEquals("cancelled", restored.state.value.runStatus)
            onMain { vm.select(null) }
            assertTrue(vm.state.value.runId.isBlank())
            assertTrue(vm.state.value.messages.isEmpty())
            onMain { vm.select(environment.id) }
            assertEquals("run-1", vm.state.value.runId)
        } finally {
            onMain { vm.state.value.environments.filter { it.name == name }.forEach { vm.remove(it.id) } }
            server.close()
        }
    }
    @Test fun lostAdmissionReplyReusesPersistedKeyAfterRecreation() {
        val server = ContractServer(dropAdmissionReply = true)
        val app = instrumentation.targetContext.applicationContext as android.app.Application
        val name = "retry-${UUID.randomUUID()}"
        val first = onMain { HermesViewModel(app) }
        var restored: HermesViewModel? = null
        try {
            onMain { first.saveEnvironment(null, name, "http://127.0.0.1:${server.port}/p/mobile", "test-token", false); first.connect() }
            await { !first.state.value.busy }
            onMain { first.send("hello") }
            await { !first.state.value.busy && first.state.value.pending }
            val key = server.idempotencyKey
            val second = onMain { HermesViewModel(app) }; restored = second
            assertTrue(second.state.value.pending)
            onMain { second.retrySubmission() }
            await { !second.state.value.busy && second.state.value.runId == "run-1" }
            assertEquals(key, server.idempotencyKey)
            assertEquals("A retry must not admit another execution", 1, server.admissions.get())
            onMain { second.select(null) }
        } finally {
            onMain { val vm = restored ?: first; vm.state.value.environments.filter { it.name == name }.forEach { vm.remove(it.id) } }
            server.close()
        }
    }
    @Test fun explicitRejectionUnlocksAndRestoresDraft() {
        val server = ContractServer(reject = true)
        val app = instrumentation.targetContext.applicationContext as android.app.Application
        val vm = onMain { HermesViewModel(app) }
        val name = "reject-${UUID.randomUUID()}"
        try {
            onMain { vm.saveEnvironment(null, name, "http://127.0.0.1:${server.port}/p/mobile", "test-token", false); vm.connect() }
            await { !vm.state.value.busy }
            onMain { vm.send("hello") }
            await { !vm.state.value.busy }
            assertFalse(vm.state.value.pending)
            assertTrue(vm.canSubmit())
            assertEquals("hello", vm.state.value.draft)
            assertTrue(vm.state.value.error.orEmpty().contains("400"))
            val next = onMain { HermesViewModel(app) }
            assertFalse(next.state.value.pending)
            assertEquals("hello", next.state.value.draft)
        } finally {
            onMain { vm.state.value.environments.filter { it.name == name }.forEach { vm.remove(it.id) } }
            server.close()
        }
    }

    @Test fun resolvingAnUnknownRunRequiresFreshConfirmationForEachGeneration() {
        val server = ContractServer(unknown = true)
        val app = instrumentation.targetContext.applicationContext as android.app.Application
        val vm = onMain { HermesViewModel(app) }
        val name = "unknown-${UUID.randomUUID()}"
        try {
            onMain {
                vm.saveEnvironment(null, name, "http://127.0.0.1:${server.port}/p/mobile", "test-token", false)
                vm.connect()
            }
            await { !vm.state.value.busy && vm.state.value.connected }
            onMain { vm.send("hello") }
            await { !vm.state.value.busy && vm.state.value.unknownRun != null }
            val original = vm.state.value.unknownRun!!
            assertFalse(vm.canSubmit())
            server.generation.incrementAndGet()
            onMain { vm.resolveUnknown(original) }
            await { !vm.state.value.busy }
            assertEquals(0, server.resolutions.get())
            assertFalse(vm.canSubmit())
            val latest = vm.state.value.unknownRun!!
            assertNotEquals(original, latest)
            onMain { vm.resolveUnknown(latest) }
            await { !vm.state.value.busy && vm.state.value.runStatus == "cancelled" }
            assertEquals(1, server.resolutions.get())
            assertEquals(1, server.admissions.get())
            assertTrue(vm.canSubmit())
        } finally {
            onMain { vm.state.value.environments.filter { it.name == name }.forEach { vm.remove(it.id) } }
            server.close()
        }
    }

    private fun await(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 8000
        while(!condition() && System.currentTimeMillis() < end) Thread.sleep(25)
        assertTrue("Timed out waiting for Hermes state", condition())
    }
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
private class ContractServer(private val dropAdmissionReply: Boolean = false, private val reject: Boolean = false, private val unknown: Boolean = false) : AutoCloseable {
    private val socket = ServerSocket(0)
    val port = socket.localPort
    val admissions = AtomicInteger()
    val stops = AtomicInteger()
    val generation = AtomicInteger(1)
    val resolutions = AtomicInteger()
    @Volatile var idempotencyKey = ""
    private val keys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val executor = Executors.newCachedThreadPool()
    init { executor.execute {
        while(!socket.isClosed) {
            val client = try { socket.accept() } catch(_: Exception) { break }
            executor.execute {
                client.use {
                    val input = it.getInputStream().bufferedReader()
                    val line = input.readLine() ?: return@use
                    val path = line.split(" ")[1]
                    val headers = mutableMapOf<String,String>()
                    while(true) { val h = input.readLine() ?: break; if(h.isEmpty()) break; headers[h.substringBefore(":").lowercase()] = h.substringAfter(":").trim() }
                    val length = headers["content-length"]?.toInt() ?: 0
                    var read = 0; val chars = CharArray(length)
                    while(read < length) { val count = input.read(chars, read, length - read); if(count < 0) break; read += count }
                    var code = 200
                    var type = "application/json"
                    val body = if(headers["authorization"] != "Bearer test-token") { code = 401; "{}" }
                    else when {
                        path == "/p/mobile/v1/capabilities" -> """{"platform":"hermes-agent","features":{"run_submission":true,"run_stop":true,"run_unknown_resolution":true,"run_events_sse":true,"runs_idempotency":{"supported":true,"durable":true,"retention_seconds":3600}},"endpoints":{"sessions":{}}}"""
                        path == "/p/mobile/health/detailed" -> """{"status":"ok"}"""
                        path.startsWith("/p/mobile/api/sessions?") -> """{"data":[]}"""
                        path == "/p/mobile/api/sessions" -> """{"session":{"id":"api-test"}}"""
                        path.startsWith("/p/mobile/api/sessions/api-test/messages") -> """{"data":[{"id":"1","role":"user","content":"hello"}]}"""
                        path == "/p/mobile/v1/runs" && reject -> { code = 400; "{}" }
                        path == "/p/mobile/v1/runs" -> {
                            idempotencyKey = headers["idempotency-key"].orEmpty()
                            if(keys.add(idempotencyKey)) {
                                admissions.incrementAndGet()
                                if(dropAdmissionReply) return@use
                            }
                            code = 202
                            if (unknown) """{"run_id":"run-1","status":"unknown"}"""
                            else """{"run_id":"run-1","status":"running"}"""
                        }
                        path.startsWith("/p/mobile/v1/runs/run-1/events") -> { type = "text/event-stream"; "id: 0\ndata: {\"event\":\"message.delta\",\"seq\":0,\"delta\":\"你好\"}\n\n" }
                        path == "/p/mobile/v1/runs/run-1/resolve-unknown" -> {
                            val payload = JSONObject(String(chars))
                            if (payload.length() == 2 && payload.optString("admission_id") == "a1" &&
                                payload.optInt("execution_generation") == generation.get()) resolutions.incrementAndGet()
                            else code = 409
                            "{}"
                        }
                        unknown && path == "/p/mobile/v1/runs/run-1" -> {
                            val status = if (resolutions.get() == 0) "unknown" else "cancelled"
                            """{"run_id":"run-1","status":"$status","admission_id":"a1","execution_generation":${generation.get()}}"""
                        }
                        path == "/p/mobile/v1/runs/run-1/stop" -> { stops.incrementAndGet(); """{"status":"stopping"}""" }
                        path == "/p/mobile/v1/runs/run-1" -> """{"run_id":"run-1","status":"${if(stops.get() > 0) "cancelled" else "running"}"}"""
                        else -> { code = 404; "{}" }
                    }
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val out = it.getOutputStream()
                    out.write("HTTP/1.1 $code OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(bytes); out.flush()
                }
            }
        }
    } }
    override fun close() { socket.close(); executor.shutdownNow() }
}
