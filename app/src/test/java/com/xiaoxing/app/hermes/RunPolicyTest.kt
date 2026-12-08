package com.xiaoxing.app.hermes

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RunPolicyTest {
    @Test fun ambiguousAndPendingSubmissionsCannotBeSentAgain() {
        for(status in listOf("unknown", "running", "queued", "stopping", "waiting_for_approval", "unrecognised_server_state")) {
            assertFalse(status, RunPolicy.canSend(status, false))
        }
        assertFalse(RunPolicy.canSend("completed", true))
        assertTrue(RunPolicy.canSend("cancelled", false))
        assertTrue(RunPolicy.canSend("", false))
    }
    @Test fun duplicateAndOlderEventsNeverAppendTwice() {
        val first = RunPolicy.applyEvent(HermesState(runStatus = "running"), "message.delta", JSONObject().put("seq", 4).put("delta", "你好"))
        val duplicate = RunPolicy.applyEvent(first, "message.delta", JSONObject().put("seq", 4).put("delta", "你好"))
        assertEquals("你好", duplicate.output)
        assertEquals(first, duplicate)
        val second = RunPolicy.applyEvent(duplicate, "message.delta", JSONObject().put("seq", 5).put("delta", "世界"))
        assertEquals("你好世界", second.output)
    }
    @Test fun finalizationEventIsNotProofOfSuccessfulExecution() {
        val current = HermesState(runStatus = "running")
        assertEquals("running", RunPolicy.applyEvent(current, "assistant.completed", JSONObject()).runStatus)
        assertEquals("running", RunPolicy.applyEvent(current, "done", JSONObject()).runStatus)
    }
    @Test fun approvalBlocksSendingUntilResolved() {
        val waiting = RunPolicy.applyEvent(HermesState(runStatus = "running"), "approval.request", JSONObject().put("request_id", "request-1").put("seq", 1))
        assertTrue(RunPolicy.active(waiting.runStatus))
        assertFalse(RunPolicy.canSend(waiting.runStatus, false))
        assertNotNull(waiting.approval)
        val resolved = RunPolicy.applyEvent(waiting, "approval.responded", JSONObject().put("seq", 2))
        assertNull(resolved.approval)
        assertEquals("running", resolved.runStatus)
    }
}
