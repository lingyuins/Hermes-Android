package com.xiaoxing.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.speech.RecognizerIntent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SpeechFlowTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun recognize(result: String?, click: () -> Unit) {
        val response = if (result == null) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            else Instrumentation.ActivityResult(Activity.RESULT_OK,
                Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(result)))
        val monitor = instrumentation.addMonitor(IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), response, true)
        try {
            click()
            app.waitUntil(5_000) { monitor.hits == 1 }
            app.waitForIdle()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun dictationAppendsRetriesAndUndoesWithoutSavingOrLosingTypedText() {
        val vm = app.runOnIdle { ViewModelProvider(app.activity)[AppViewModel::class.java] }
        app.waitUntil(5_000) { vm.ready.value }
        val original = vm.localDraft.value
        val notes = vm.notes.value
        try {
            app.runOnIdle { vm.localDraft.value = "原始草稿" }
            app.onNode(hasText("原始草稿") and hasSetTextAction()).assertIsDisplayed()
            if (Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(app.activity.packageManager) == null) {
                app.onNodeWithContentDescription("追加语音输入").assertDoesNotExist()
                app.onNodeWithContentDescription("保存到本机").assertIsEnabled()
                return
            }
            recognize("周一") { app.onNodeWithContentDescription("追加语音输入").performClick() }
            app.waitUntil(5_000) { vm.localDraft.value == "原始草稿周一" }
            recognize(null) { app.onNodeWithText("重录").performClick() }
            app.onNode(hasText("原始草稿周一") and hasSetTextAction()).assertIsDisplayed()
            recognize("周二") { app.onNodeWithText("重录").performClick() }
            app.waitUntil(5_000) { vm.localDraft.value == "原始草稿周二" }
            app.onNodeWithText("撤销本段").performClick()
            app.onNode(hasText("原始草稿") and hasSetTextAction()).assertIsDisplayed()
            assertEquals(notes, vm.notes.value)
        } finally {
            app.runOnIdle { vm.localDraft.value = original }
        }
    }

    @Test fun readingPreferencesSurviveRecreation() {
        app.onNodeWithContentDescription("设置").performClick()
        app.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("语音与朗读"))
        app.onNodeWithText("语音与朗读").performClick()
        val originalRate = app.onNode(isSelected() and hasText("×", substring = true)).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        val newRate = if (originalRate == "1.25×") "1.5×" else "1.25×"
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("settings", 0)
        val originalAutomatic = preferences.getBoolean("speechAutomatic", false)
        try {
            app.onNodeWithText(newRate).performClick()
            if (!originalAutomatic) app.onNodeWithText("自动朗读新回复").performClick()
            app.activityRule.scenario.recreate()
            app.onNodeWithText(newRate).assertIsSelected()
            app.onNodeWithText("自动朗读新回复").assertIsDisplayed()
            assertTrue(preferences.getBoolean("speechAutomatic", false))
        } finally {
            if (!originalAutomatic && app.onAllNodesWithText("自动朗读新回复").fetchSemanticsNodes().isNotEmpty()) {
                app.onNodeWithText("自动朗读新回复").performClick()
            }
            if (app.onAllNodesWithText(originalRate).fetchSemanticsNodes().isNotEmpty()) {
                app.onNodeWithText(originalRate).performClick()
            }
        }
    }

    @Test fun systemTextToSpeechStartsAndStopsCleanlyWhenAvailable() {
        app.onNodeWithContentDescription("设置").performClick()
        app.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("语音与朗读"))
        app.onNodeWithText("语音与朗读").performClick()
        app.waitUntil(20_000) {
            app.onAllNodesWithText("试听").fetchSemanticsNodes().isNotEmpty() ||
                app.onAllNodesWithText("系统朗读服务不可用，请检查文字转语音引擎。").fetchSemanticsNodes().isNotEmpty()
        }
        if (app.onAllNodesWithText("试听").fetchSemanticsNodes().isNotEmpty()) {
            app.onNodeWithText("试听").performClick()
            app.waitUntil(10_000) {
                app.onAllNodesWithText("正在朗读").fetchSemanticsNodes().isNotEmpty() ||
                    app.onAllNodesWithText("准备朗读…").fetchSemanticsNodes().isNotEmpty() ||
                    app.onAllNodesWithText("朗读失败，请检查系统语音包或更换音色。").fetchSemanticsNodes().isNotEmpty() ||
                    app.onAllNodesWithText("无法开始朗读，请检查系统语音服务。").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(app.onAllNodesWithText("朗读失败，请检查系统语音包或更换音色。").fetchSemanticsNodes().isEmpty())
            assertTrue(app.onAllNodesWithText("无法开始朗读，请检查系统语音服务。").fetchSemanticsNodes().isEmpty())
            app.onNodeWithContentDescription("停止朗读").performClick()
            app.onNodeWithText("试听").assertIsDisplayed()
        }
    }
}
