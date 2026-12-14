package com.xiaoxing.app.hermes

import org.junit.Assert.*
import org.junit.Test

class ChatSpeechTest {
    private val env = Environment(id = "phone", name = "Hermes", baseUrl = "https://example.org")
    private val previous = RemoteRow("10", "assistant", "上一条")
    private val idle = HermesState(active = env, connected = true, sessionId = "work",
        runStatus = "completed", messages = listOf(previous), output = previous.body)
    private val sending = idle.copy(runStatus = "submitting", pending = true, output = "",
        sentPrompt = SentPrompt("问题", previous.id))
    private val running = sending.copy(runStatus = "running", pending = false)

    @Test fun retryReplacesOnlyTheLastRecordingAndRejectsLateResults() {
        val draft = "原稿 😀"
        val first = idle.recognizedDraft(idle.dictationKey(draft), draft, draft.length, listOf("", " 周二 "))!!
        assertEquals("原稿 😀周二", first.text)
        val key = idle.dictationKey(first.text)
        val words = listOf("周三")
        val second = idle.recognizedDraft(key, first.text, first.prefix.length, words)!!
        assertEquals("原稿 😀周三", second.text)
        assertEquals(draft, second.prefix)
        assertNull(idle.recognizedDraft(key, first.text + "修改", first.prefix.length, words))
        assertNull(idle.recognizedDraft(key, first.text, first.prefix.length, emptyList()))
        for (changed in listOf(idle.copy(sessionId = "other"), idle.copy(active = env.copy(profile = "other")),
            idle.copy(active = env.copy(id = "other")), idle.copy(active = null))) {
            assertNull(changed.recognizedDraft(key, first.text, first.prefix.length, words))
        }
    }

    @Test fun completionIsReadOnceEvenWhenBothDoneAndHistoryArrive() {
        val tracker = LiveReplyTracker()
        val done = running.copy(runStatus = "completed", output = "完整回答")
        val synced = done.copy(messages = idle.messages + RemoteRow("12", "assistant", done.output))
        assertNull(tracker.update(HermesState(), idle, false))
        assertNull(tracker.update(idle, sending, false))
        assertNull(tracker.update(sending, running.copy(output = "完整"), false))
        assertEquals(LiveReply(ChatScope("phone"), "work", "完整回答"), tracker.update(running, done, false))
        assertNull(tracker.update(done, done, false))
        assertNull(tracker.update(done, synced, false))
    }

    @Test fun historyFallbackNeedsANewAssistantRowAndAllowsIdenticalAnswers() {
        val tracker = LiveReplyTracker()
        val done = running.copy(runStatus = "completed")
        tracker.update(idle, sending, false)
        assertNull(tracker.update(sending, done, false))
        val tool = done.copy(messages = done.messages + RemoteRow("11", "tool", "工具结果"))
        assertNull(tracker.update(done, tool, false))
        val updated = tool.copy(messages = tool.messages + previous.copy(id = "12"), sentPrompt = null)
        assertEquals(previous.body, tracker.update(tool, updated, false)?.text)
    }

    @Test fun cancelledFailedDisconnectedOrReplayedTurnsStaySilent() {
        for (outcome in listOf(running.copy(connected = false), running.copy(sessionId = "other"),
            running.copy(active = env.copy(profile = "other")), running.copy(runStatus = "failed"),
            running.copy(runStatus = "cancelled"), running.copy(runStatus = "stopping"),
            running.copy(runStatus = "unknown"))) {
            val tracker = LiveReplyTracker()
            tracker.update(idle, sending, false)
            assertNull(tracker.update(sending, outcome, false))
            assertNull(tracker.update(outcome, idle, false))
        }
        val tracker = LiveReplyTracker()
        tracker.update(idle, sending, false)
        assertNull(tracker.update(sending, idle, true))
        assertNull(tracker.update(idle, idle, false))
    }

    @Test fun automaticDictationSendRequiresAnActiveReadyContinuousSession() {
        val available = idle.copy(features = setOf("run_submission"))
        val dictation = Dictation("", "  继续  ")
        assertEquals("继续", available.continuousDictationText("work", dictation))
        assertNull(available.continuousDictationText(null, dictation))
        assertNull(available.continuousDictationText("other", dictation))
        assertNull(available.copy(connected = false).continuousDictationText("work", dictation))
        assertNull(available.copy(busy = true).continuousDictationText("work", dictation))
        assertNull(available.copy(features = emptySet()).continuousDictationText("work", dictation))
        assertNull(available.copy(approval = "pending").continuousDictationText("work", dictation))
        assertNull(available.copy(active = null).continuousDictationText("work", dictation))
        assertNull(available.continuousDictationText("work", Dictation("", "  ")))
    }

    @Test fun resumeUsesTheCurrentWordAndIgnoresRetiredPlaybackCallbacks() {
        val cursor = SpeechCursor("第一句。第二句。第三句。")
        assertEquals("第一句。第二句。第三句。", cursor.begin("a"))
        cursor.range("a", 0)
        cursor.activate("a")
        cursor.range("a", 4)
        cursor.pause()
        cursor.range("a", 8)
        assertEquals("第二句。第三句。", cursor.begin("b"))
        assertFalse(cursor.advance("a"))
        cursor.range("b", 0)
        cursor.activate("b")
        cursor.range("b", 4)
        cursor.pause()
        assertEquals("第三句。", cursor.begin("c"))
        assertFalse(cursor.advance("c"))
    }

    @Test fun delayedStartAfterRangeDoesNotEraseThePausePoint() {
        val cursor = SpeechCursor("前言前言。正文第一句。正文第二句。")
        cursor.begin("one")
        cursor.range("one", 12)
        assertTrue(cursor.activate("one"))
        cursor.pause()
        assertEquals("正文第二句。", cursor.begin("two"))
    }

    @Test fun longReadingsPreserveSurrogatePairsAndResumeWithinTheCurrentPassage() {
        val text = "问".repeat(159) + "😀" + "继续。".repeat(2000)
        val cursor = SpeechCursor(text)
        val output = StringBuilder()
        var index = 0
        do {
            val part = cursor.begin(index.toString())
            assertTrue(part.length in 1..160)
            assertFalse(part.last().isHighSurrogate())
            assertFalse(part.first().isLowSurrogate())
            cursor.pause()
            assertEquals(part, cursor.begin("resume-$index"))
            output.append(part)
            val more = cursor.advance("resume-$index")
            index++
        } while (more)
        assertEquals(text, output.toString())
    }
}
