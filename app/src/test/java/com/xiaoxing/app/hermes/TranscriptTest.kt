package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TranscriptTest {
    private fun frame(seq: Int = -1, text: String = "", offset: Int = -1, session: String = "runtime", turn: String = "turn"): JSONObject =
        JSONObject().put("seq", seq).put("session_id", session).put("payload", JSONObject()
            .put("text", text).put("turn_id", turn).put("segment", 0).apply { if (offset >= 0) put("offset", offset) })
    private fun initial() = HermesState(sessionId = "stored", runtimeSessionId = "runtime", runStatus = "running")

    @Test fun stableServerIdentityWinsAndHiddenScaffoldingDoesNotRender() {
        val messages = JSONArray("""[
          {"id":41,"role":"assistant","content":"private","display_content":"public"},
          {"row_id":42,"role":"assistant","text":"next"},
          {"id":43,"role":"user","display_kind":"hidden","content":"scaffolding"},
          {"role":"user","content":[{"type":"image","data":"secret"},{"type":"text","text":"visible"}]}
        ]""")
        val rows = Transcript.rows(messages, 20)
        assertEquals(listOf("41", "42", "position:23"), rows.map { it.id })
        assertEquals(listOf("public", "next", "visible"), rows.map { it.body })
        assertEquals(rows, Transcript.rows(messages, 20))
    }

    @Test fun differentSessionCannotAdvanceWatermarkOrAppendText() {
        val state = initial().copy(lastSeq = 9, output = "kept")
        assertEquals(state, DashboardEvents.apply(state, "message.delta", frame(100, "bad", session = "other")))
    }

    @Test fun duplicateSequencesAndOverlappingUtf16OffsetsAppendOnlyUnseenTail() {
        val first = DashboardEvents.apply(initial(), "message.delta", frame(4, "😀好", 0))
        assertEquals("😀好", first.output)
        assertFalse(first.pending)
        assertEquals(first, DashboardEvents.apply(first, "message.delta", frame(4, "😀好", 0)))
        val second = DashboardEvents.apply(first, "message.delta", frame(5, "好世界", 2))
        assertEquals("😀好世界", second.output)
        assertFalse(second.pending)
        val repeated = DashboardEvents.apply(second, "message.delta", frame(6, "😀好世界", 0))
        assertEquals("😀好世界", repeated.output)
        assertFalse(repeated.pending)
    }

    @Test fun offsetGapIsQuarantinedUntilAuthoritativeCompletion() {
        val gap = DashboardEvents.apply(initial(), "message.delta", frame(1, "tail", 10))
        assertTrue(gap.streamGap)
        assertEquals("", gap.output)
        val late = DashboardEvents.apply(gap, "message.delta", frame(2, "wrong", 0))
        assertEquals("", late.output)
        val completed = DashboardEvents.apply(late, "message.complete", frame(3, "full answer"))
        assertEquals("full answer", completed.output)
        assertFalse(completed.streamGap)
        assertEquals("completed", completed.runStatus)
    }

    @Test fun repeatedStartAndRetiredTurnDoNotEraseOrPolluteCurrentReply() {
        val started = DashboardEvents.apply(initial(), "message.start", frame(1))
        val text = DashboardEvents.apply(started, "message.delta", frame(2, "current", 0))
        val duplicateStart = DashboardEvents.apply(text, "message.start", frame(3))
        assertEquals("current", duplicateStart.output)
        assertEquals("current", DashboardEvents.apply(duplicateStart, "message.delta", frame(4, "old", turn = "old-turn")).output)
        val completed = DashboardEvents.apply(text, "message.complete", frame(3, "current"))
        assertEquals("current", DashboardEvents.apply(completed, "message.delta", frame(4, "late")).output)
    }

    @Test fun doneCannotUnlockPausedApprovalAndCancellationOnlyClearsMatchingRequest() {
        val approval = DashboardEvents.approval(JSONObject("""{"id":"srq-1","params":{"request_id":"req-1","command":"rm tmp","choices":["deny"]}}"""))
        assertEquals(listOf("deny"), JSONObject(approval).getJSONArray("choices").let { List(it.length()) { i -> it.getString(i) } })
        val state = initial().copy(approval = approval, runStatus = "waiting_for_approval")
        assertEquals("waiting_for_approval", DashboardEvents.apply(state, "message.done", frame(2)).runStatus)
        assertNotNull(DashboardEvents.apply(state, "request.cancel", JSONObject().put("id", "other")).approval)
        assertNull(DashboardEvents.apply(state, "request.cancel", JSONObject().put("id", "srq-1")).approval)
    }
}
