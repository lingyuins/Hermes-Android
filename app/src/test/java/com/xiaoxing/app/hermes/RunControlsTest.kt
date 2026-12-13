package com.xiaoxing.app.hermes

import com.xiaoxing.app.hermes.runtime.LocalPhase
import com.xiaoxing.app.hermes.runtime.LocalRuntimeStatus
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RunControlsTest {
    private val env = Environment(name = "test", baseUrl = "https://example.org")
    private val live = HermesState(active = env, runId = "r1", runStatus = "running", connected = true,
        features = setOf("run_unknown_resolution", "run_stop"))
    private val unknown = """{"run_id":"r1","status":"unknown","admission_id":"a1","execution_generation":3}"""
    private val question = """{"kind":"clarify","prompt_id":"q","execution_generation":3,"question":"哪几项？","choices":["甲","乙"],"multi_select":true}"""
    private val approval = """{"kind":"approval","prompt_id":"p","execution_generation":3,"command":"read","choices":["once","deny","always"]}"""

    @Test fun repeatedNewChatsHaveNoClientAssignedTitle() {
        MockWebServer().use { server ->
            server.start()
            val local = env.copy(baseUrl = "http://127.0.0.1:${server.port}/p/mobile")
            RemoteConnection(local, "test", "") {}.use { client ->
                for (id in listOf("a", "b")) {
                    server.enqueue(MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json")
                        .setBody("""{"session":{"id":"$id"}}"""))
                    assertEquals(id, client.createSession().getString("id"))
                    val request = server.takeRequest()
                    assertEquals("POST", request.method)
                    assertEquals("/p/mobile/api/sessions", request.path)
                    assertFalse(JSONObject(request.body.readUtf8()).has("title"))
                }
            }
        }
    }

    @Test fun onlyExactUnknownAdmissionOnCapableApiCanBeResolved() {
        val state = live.withRunSnapshot(JSONObject(unknown))
        assertFalse(state.taskSettled)
        assertFalse(state.canStopChat)
        assertTrue(state.canResolveUnknown)
        val target = state.unknownRun!!
        assertEquals(UnknownRun("r1", "a1", 3), target)
        assertEquals(setOf("admission_id", "execution_generation"), target.body().keys().asSequence().toSet())
        assertFalse(state.copy(pending = true).canResolveUnknown)
        assertFalse(state.copy(features = emptySet()).canResolveUnknown)
        assertFalse(state.copy(connected = false).canResolveUnknown)
        assertFalse(state.copy(active = env.copy(protocol = ConnectionProtocol.DASHBOARD)).canResolveUnknown)
        assertNotEquals(target, state.withRunSnapshot(JSONObject(unknown).put("execution_generation", 4)).unknownRun)
        assertThrows(IllegalArgumentException::class.java) { state.withRunSnapshot(JSONObject(unknown).put("run_id", "r2")) }
        for (bad in listOf(-1, 3.1, "3", JSONObject.NULL)) {
            assertFalse(state.withRunSnapshot(JSONObject(unknown).put("execution_generation", bad)).canResolveUnknown)
        }
        val settled = state.withRunSnapshot(JSONObject(unknown).put("status", "cancelled"))
        assertNull(settled.unknownRun)
        assertTrue(settled.taskSettled)
    }

    @Test fun reconnectRestoresBothPromptsAndUsesExactResponseContract() {
        val state = live.withRunSnapshot(JSONObject("""{"run_id":"r1","status":"waiting_for_approval",
            "execution_generation":3,"pending_controls":[$approval,$question]}"""))
        assertFalse(state.taskSettled)
        val (approve, clarify) = state.prompts
        assertEquals("等待你补充信息", state.taskLabel())
        assertTrue(clarify.multiple)
        assertEquals(listOf("甲", "乙"), clarify.choices)
        assertEquals(setOf("request_id", "execution_generation", "answer"), clarify.body("甲").keys().asSequence().toSet())
        assertEquals("q", clarify.body("").getString("request_id"))
        assertEquals("甲\n乙", clarify.body("甲\n乙").getString("answer"))
        assertEquals(setOf("request_id", "execution_generation", "choice"), approve.body("once").keys().asSequence().toSet())
        assertEquals(3, approve.body("deny").getInt("execution_generation"))
        assertThrows(IllegalArgumentException::class.java) { approve.body("always") }
        assertThrows(IllegalArgumentException::class.java) { approve.copy(text = "").body("once") }
        assertTrue(state.withRunSnapshot(JSONObject("""{"status":"completed"}""")).prompts.isEmpty())
    }

    @Test fun streamDeduplicatesPromptsAndStaleSettlementCannotDismissCurrentPrompt() {
        val ask = RunPolicy.applyEvent(live, "clarify.request", JSONObject(question))
        val both = RunPolicy.applyEvent(ask, "approval.request", JSONObject(approval))
        assertEquals(2, RunPolicy.applyEvent(both, "clarify.request", JSONObject(question)).prompts.size)
        assertEquals(both, RunPolicy.applyEvent(both, "clarify.settled", JSONObject(question).put("execution_generation", 2)))
        val remaining = RunPolicy.applyEvent(both, "clarify.settled", JSONObject(question))
        assertEquals("等待你的确认", remaining.taskLabel())
        assertTrue(RunPolicy.applyEvent(remaining, "approval.settled", JSONObject(approval)).prompts.isEmpty())
    }

    @Test fun compatibilityModeOnlyRestrictsLocalScheduler() {
        val local = LocalRuntimeStatus(LocalPhase.Running, apiOnly = true)
        assertTrue(local.summary.contains("兼容"))
        assertFalse(live.copy(local = local).schedulerUnavailable)
        val managed = live.copy(active = env.copy(local = true), local = local)
        assertTrue(managed.schedulerUnavailable)
        assertFalse(managed.copy(local = local.copy(apiOnly = false)).schedulerUnavailable)
        assertFalse(local.advance(LocalPhase.WaitingModel).summary.contains("兼容"))
        assertFalse(local.fail("意外退出").apiOnly)
    }
}
