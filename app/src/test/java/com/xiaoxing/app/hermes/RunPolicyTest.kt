package com.xiaoxing.app.hermes

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RunPolicyTest {
    @Test fun onlyDefinitiveErrorsUnlockAnInitialSubmission() {
        for (code in listOf(400, 401, 403, 413, 422)) assertTrue(SubmissionPolicy.rejected(code))
        for (code in listOf(408, 409, 429, 500, 502, 504)) assertFalse(SubmissionPolicy.rejected(code))
    }

    @Test fun replaysRequireOriginalAndCurrentProtection() {
        val cap = JSONObject("""{"features":{"runs_idempotency":{"supported":true,"durable":true,"retention_seconds":120}}}""")
        val ttl = SubmissionPolicy.retention(cap)
        assertEquals(120000L, ttl)
        val record = SubmissionPolicy.record(ttl, "scope", 100000, 1000)
        fun safe(now: Long = 120000, elapsed: Long = 21000, scope: String = "scope", current: Long = ttl) =
            SubmissionPolicy.canReplay(record, current, scope, now, elapsed)
        assertTrue(safe())
        assertFalse(safe(scope = "changed"))
        assertFalse(safe(current = 65000))
        assertFalse(safe(now = 160000, elapsed = 61000))
        assertFalse(safe(now = 50000))
        assertFalse(safe(elapsed = 500))
        assertFalse(safe(elapsed = 50000))
        assertFalse(SubmissionPolicy.canReplay(null, ttl, "scope", 120000, 21000))
        cap.getJSONObject("features").getJSONObject("runs_idempotency").put("durable", false)
        assertFalse(safe(current = SubmissionPolicy.retention(cap)))
    }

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
