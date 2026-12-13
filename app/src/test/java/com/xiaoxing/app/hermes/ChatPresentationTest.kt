package com.xiaoxing.app.hermes

import org.junit.Assert.*
import org.junit.Test

class ChatPresentationTest {
    private val first = RemoteRow("1", "user", "你好")
    private val second = RemoteRow("2", "assistant", "你好呀")

    @Test fun streamIsReplacedByServerRowsWithoutDroppingIdenticalTurns() {
        val state = HermesState(messages = listOf(first, second),
            sentPrompt = SentPrompt("你好", second.id), output = "你好呀")
        assertEquals(ChatTail("你好", "你好呀"), state.chatTail())
        val accepted = state.copy(messages = state.messages + first.copy(id = "3"))
        assertEquals(ChatTail(null, "你好呀"), accepted.chatTail())
        val complete = accepted.copy(messages = accepted.messages + second.copy(id = "4"))
        assertEquals(ChatTail(null, null), complete.chatTail())
        assertEquals(4, complete.messages.size)
    }

    @Test fun echoAppearsBeforeFirstTokenAndSurvivesOlderPage() {
        val start = HermesState(sentPrompt = SentPrompt("你好", null))
        assertEquals(ChatTail("你好", null), start.chatTail())
        val next = start.copy(messages = listOf(second), sentPrompt = SentPrompt("你好", second.id))
        assertEquals(next.chatTail(), next.copy(messages = listOf(first, second)).chatTail())
    }

    @Test fun toolOrUserWithSameTextCannotHideAnAssistantReply() {
        for (role in listOf("tool", "user", "system")) {
            val state = HermesState(messages = listOf(second.copy(title = role)), output = second.body)
            assertEquals(second.body, state.chatTail().reply)
        }
    }

    @Test fun switchingRequiresSettledTaskAndLiveConnection() {
        val ready = HermesState(connected = true, runStatus = "completed")
        assertTrue(ready.canSwitchChat)
        assertFalse(ready.copy(connected = false).canSwitchChat)
        assertFalse(ready.copy(approval = "{}").canSwitchChat)
        assertFalse(ready.copy(busy = true).canSwitchChat)
        assertFalse(ready.copy(pending = true).canSwitchChat)
        assertFalse(ready.copy(runStatus = "unknown").canSwitchChat)
        assertFalse(ready.copy(runStatus = "running").canSwitchChat)
    }

    @Test fun stopOnlyTargetsAnIdentifiedActiveRun() {
        val state = HermesState(connected = true, runStatus = "running", features = setOf("run_stop"))
        assertFalse(state.canStopChat)
        val live = state.copy(runId = "one")
        assertTrue(live.canStopChat)
        assertFalse(live.copy(features = emptySet()).canStopChat)
        assertFalse(live.copy(runStatus = "stopping").canStopChat)
        assertFalse(live.copy(runStatus = "completed").canStopChat)
        val dashboard = Environment(name = "D", baseUrl = "https://example.org", protocol = ConnectionProtocol.DASHBOARD)
        assertTrue(state.copy(active = dashboard, runtimeSessionId = "runtime").canStopChat)
        assertFalse(state.copy(active = dashboard, sessionId = "stored").canStopChat)
    }

    @Test fun historySearchUsesTitlesAndIdentifiersWithoutReordering() {
        val rows = listOf(RemoteRow("abc", "今日计划"), RemoteRow("ID-2", "周末计划"), RemoteRow("3", "Notes"))
        assertEquals(rows.take(2), rows.matchingSessions(" 计划 "))
        assertEquals(listOf(rows[1]), rows.matchingSessions("id-2"))
        assertEquals(listOf(rows[2]), rows.matchingSessions("NOTES"))
        assertSame(rows, rows.matchingSessions(" "))
    }

    @Test fun quoteFormattingPreservesMultilineTextAndExistingDraft() {
        val quoted = "> first\n> second\n\n"
        assertEquals(quoted, quotedDraft("", "first\nsecond"))
        assertEquals("draft\n\n$quoted", quotedDraft("draft", "first\nsecond"))
        assertEquals("> from chat\n\n", quotedDraft("", "  from chat  "))
    }

    @Test fun anUncertainOrApprovalStateWinsOverNormalProgress() {
        val state = HermesState(pending = true, runStatus = "submitting", busy = true)
        assertEquals("正在发送", state.taskLabel())
        assertEquals("发送结果待确认", state.copy(busy = false).taskLabel())
        assertEquals("等待你的确认", state.copy(approval = "{}").taskLabel())
    }
}
