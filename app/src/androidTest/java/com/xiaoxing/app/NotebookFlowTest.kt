package com.xiaoxing.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.xiaoxing.app.data.LocalNotebook
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class NotebookFlowTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun createMemoryDetailsAndDelete() {
        app.onNode(hasText("记忆") and hasClickAction()).performClick()
        app.onNodeWithContentDescription("添加记忆", useUnmergedTree = true).performClick()
        val title = "回归验证-${UUID.randomUUID().toString().take(8)}"
        app.onAllNodes(hasSetTextAction())[0].performTextInput(title)
        app.onAllNodes(hasSetTextAction())[1].performTextInput("喜欢安静的早晨")
        app.activityRule.scenario.recreate()
        app.onNodeWithText(title).assertIsDisplayed()
        app.onNodeWithText("喜欢安静的早晨").assertIsDisplayed()
        app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasText(title) and hasClickAction()).performClick()
        app.onNodeWithText("喜欢安静的早晨").assertIsDisplayed()
        app.onNodeWithText("删除", useUnmergedTree = true).performClick()
        app.onNodeWithText("确认删除", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun localChatMessageCanBeSavedAsMemory() {
        val runId = UUID.randomUUID().toString().take(8)
        val message = "长期偏好：安静环境 $runId"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        app.onNode(hasText("聊天") and isSelected()).assertIsDisplayed()
        val keyboardButton = app.onAllNodesWithContentDescription("键盘输入").fetchSemanticsNodes()
        if (keyboardButton.isNotEmpty()) app.onNodeWithContentDescription("键盘输入").performClick()
        app.waitUntil(5_000) { app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasSetTextAction()).performTextInput(message)
        app.onNodeWithContentDescription("保存到本机", useUnmergedTree = true).performClick()
        app.waitUntil(5_000) { LocalNotebook(context).load().any { it.title == message } }
        app.waitUntil(5_000) {
            app.onAllNodesWithContentDescription("消息操作").fetchSemanticsNodes().isNotEmpty()
        }
        app.onNodeWithContentDescription("消息操作").performClick()
        app.onNodeWithText("保存为记忆").performClick()
        app.onNode(hasText("记忆") and hasClickAction()).performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasText(message) and hasClickAction()).performClick()
        app.onNodeWithText("来源 · 本机记录", substring = true).assertIsDisplayed()
        app.onNodeWithText(message, useUnmergedTree = true).assertIsDisplayed()
        app.onNodeWithText("删除", useUnmergedTree = true).performClick()
        app.onNodeWithText("确认删除", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(message).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun taskNotificationOpensItsSavedDetailAndIsConsumed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        app.onNode(hasText("Today") and hasClickAction()).performClick()
        app.onNodeWithText("添加").performScrollTo().performClick()
        val title = "通知待办-${UUID.randomUUID().toString().take(8)}"
        app.onAllNodes(hasSetTextAction())[0].performTextInput(title)
        app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }

        val task = LocalNotebook(context).load().single { it.title == title }
        val intent = NotificationCenter.openIntent(context, NotificationCenter.taskTarget(task.id))
        app.onNode(hasText(title) and hasClickAction()).performClick()
        app.onNodeWithText("编辑", useUnmergedTree = true).performClick()
        val editedTitle = "$title · 已更新"
        app.onAllNodes(hasSetTextAction())[0].performTextReplacement(editedTitle)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        app.activityRule.scenario.onActivity { activity ->
            instrumentation.callActivityOnNewIntent(activity, intent)
        }
        app.onAllNodesWithText(editedTitle).assertCountEquals(1)
        var pendingTarget: android.net.Uri? = null
        app.activityRule.scenario.onActivity { pendingTarget = it.notificationTarget }
        assertEquals(intent.data, pendingTarget)

        app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()

        app.onNodeWithText("编辑", useUnmergedTree = true).assertIsDisplayed()
        app.onAllNodesWithText(editedTitle).assertCountEquals(2)
        app.activityRule.scenario.onActivity { pendingTarget = it.notificationTarget }
        assertNull(pendingTarget)
        app.onNodeWithText("删除", useUnmergedTree = true).performClick()
        app.onNodeWithText("确认删除", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(editedTitle).fetchSemanticsNodes().isEmpty() }
    }
}
