package com.xiaoxing.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.xiaoxing.app.data.LocalNotebook
import com.xiaoxing.app.data.NoteKind
import com.xiaoxing.app.hermes.ChatHistoryStore
import com.xiaoxing.app.hermes.ChatScope
import com.xiaoxing.app.hermes.Environment
import com.xiaoxing.app.hermes.EnvironmentStore
import com.xiaoxing.app.hermes.HermesViewModel
import com.xiaoxing.app.hermes.RemoteRow
import java.io.File
import java.time.LocalDate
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

    @Test fun memoryCanBeTaggedPinnedAndFoundByTag() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "分类记忆-${UUID.randomUUID().toString().take(8)}"
        app.onNode(hasText("记忆") and hasClickAction()).performClick()
        app.onNodeWithContentDescription("添加记忆", useUnmergedTree = true).performClick()
        app.onAllNodes(hasSetTextAction())[0].performTextInput(title)
        val tags = app.onAllNodes(hasSetTextAction())[2]
        tags.performTextInput("工作")
        tags.performTextInput("，")
        tags.performTextInput("偏好")
        app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasText(title) and hasClickAction()).performScrollTo().performClick()
        app.onNodeWithText("置顶", useUnmergedTree = true).performClick()
        app.onNodeWithContentDescription("返回").performClick()
        app.waitUntil(5_000) {
            app.onAllNodesWithText("工作", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        app.onAllNodesWithText("工作", substring = true)[0].performClick()
        app.onNodeWithText(title).assertIsDisplayed()
        val saved = LocalNotebook(context).load().single { it.title == title }
        assertEquals(listOf("工作", "偏好"), saved.tags)
        assertEquals(true, saved.pinned)

        app.onNode(hasText("聊天") and hasClickAction()).performClick()
        app.onNodeWithContentDescription("搜索本地记录").performClick()
        app.onNode(hasSetTextAction()).performTextInput("偏好")
        app.onNodeWithText(title).assertIsDisplayed()
        app.onNodeWithText("待办").performClick()
        app.onNodeWithText(title).assertDoesNotExist()
        app.onNodeWithText("记忆").performClick()
        app.onNodeWithText(title).assertIsDisplayed()
        app.onNodeWithText("展开全文", useUnmergedTree = true).performScrollTo().performClick()
        app.onNodeWithContentDescription("返回").performClick()
        app.onNodeWithText(title).assertIsDisplayed()

        app.onNodeWithContentDescription("返回").performClick()
        app.onNode(hasText("记忆") and hasClickAction()).performClick()
        app.onNodeWithText(title).performScrollTo().performClick()
        app.onNodeWithText("删除", useUnmergedTree = true).performClick()
        app.onNodeWithText("确认删除", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { LocalNotebook(context).load().none { it.title == title } }
    }

    @Test fun paddedSearchOpensEncryptedHistoryOffline() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Selecting the first environment creates notification channels and can open a system dialog.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val store = EnvironmentStore(context)
        val history = ChatHistoryStore(File(context.filesDir, "hermes-history"), store::encrypt, store::decrypt)
        val environment = Environment(name = "离线检索", baseUrl = "http://127.0.0.1:8642")
        val vm = app.runOnIdle { ViewModelProvider(app.activity)[HermesViewModel::class.java] }
        val previous = store.active()
        val message = "会议纪要-${UUID.randomUUID()}"
        store.save(environment, "offline-test")
        try {
            history.save(ChatScope(environment.id), "cached", listOf(RemoteRow("m1", "assistant", message)))
            app.runOnIdle { vm.select(environment.id) }
            app.onNodeWithContentDescription("历史会话").performClick()
            app.onNodeWithText("搜索本地记录").performClick()
            app.onNode(hasSetTextAction()).performTextInput("  会议纪要  ")
            app.waitUntil(5_000) { app.onAllNodesWithText("查看缓存会话").fetchSemanticsNodes().isNotEmpty() }
            app.onNodeWithText("查看缓存会话").performScrollTo().performClick()
            app.waitUntil(5_000) { app.onAllNodesWithText("离线 · 正在显示缓存").fetchSemanticsNodes().isNotEmpty() }
            app.onNodeWithText(message).assertIsDisplayed()
            app.onNode(hasText("聊天") and isSelected()).assertIsDisplayed()
            assertEquals("cached", vm.state.value.sessionId)
            assertNull(vm.state.value.error)
        } finally {
            app.runOnIdle {
                vm.remove(environment.id)
                if (previous != null) vm.select(previous)
            }
        }
    }

    private fun saveLocalMessage(message: String) {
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
    }

    @Test fun localChatMessageCanBeSavedAsMemory() {
        val message = "长期偏好：安静环境 ${UUID.randomUUID().toString().take(8)}"
        saveLocalMessage(message)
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
        app.onNode(hasText("聊天") and hasClickAction()).performClick()
        app.onNodeWithText(message).performClick()
        app.onNodeWithText("删除", useUnmergedTree = true).performScrollTo().performClick()
        app.onNodeWithText("确认删除", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText(message).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun chatBecomesAnEditableTaskAndReusablePromptWithoutReplacingTheDraft() {
        val marker = UUID.randomUUID().toString().take(8)
        val message = "整理{{主题}}的要点 $marker"
        val vm = app.runOnIdle { ViewModelProvider(app.activity)[AppViewModel::class.java] }
        val taskTitle = "整理资料 $marker"
        val ideaTitle = "提纲模板 $marker"
        val today = LocalDate.now().toString()
        saveLocalMessage(message)
        try {
            app.onNodeWithContentDescription("消息操作").performClick()
            app.onNodeWithText("转为待办").performClick()
            app.onNodeWithText("取消", useUnmergedTree = true).performScrollTo().performClick()
            app.onNodeWithContentDescription("消息操作").performClick()
            app.onNodeWithText("转为待办").performClick()
            app.onNode(hasText(message) and hasSetTextAction()).performTextReplacement(taskTitle)
            app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()
            app.waitUntil(5_000) { vm.notes.value.any { it.title == taskTitle } }
            val task = vm.notes.value.single { it.kind == NoteKind.TASK && marker in it.title }
            assertEquals(today, task.dueDate)
            assertEquals(taskTitle, task.title)

            app.onNodeWithContentDescription("消息操作").performClick()
            app.onNodeWithText("保存为灵感").performClick()
            app.onAllNodes(hasSetTextAction())[0].performTextReplacement(ideaTitle)
            app.onAllNodes(hasSetTextAction())[2].performTextInput("写作")
            app.onNodeWithText("置顶", useUnmergedTree = true).performScrollTo().performClick()
            app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()
            app.waitUntil(5_000) { vm.notes.value.any { it.title == ideaTitle } }
            app.runOnIdle { vm.localDraft.value = "已有草稿" }
            app.onNodeWithText("灵感").performClick()
            app.onNodeWithContentDescription("查看我的灵感").performClick()
            app.onNode(hasText("写作") and !hasText(ideaTitle)).performClick()
            app.onNodeWithText(ideaTitle).performScrollTo().performClick()
            app.onNodeWithText("已置顶").assertIsDisplayed()
            app.onNode(hasSetTextAction()).performTextInput("项目进度")
            app.activityRule.scenario.recreate()
            app.onNodeWithText("加入聊天草稿", useUnmergedTree = true).performScrollTo().performClick()
            app.onNode(hasText("已有草稿\n整理项目进度的要点 $marker") and hasSetTextAction()).assertIsDisplayed()
            assertEquals(1, vm.notes.value.count { it.kind == NoteKind.MESSAGE && marker in it.title })
        } finally {
            val ids = vm.notes.value.filter { marker in it.title }.map { it.id }
            for (id in ids) {
                app.runOnIdle { vm.delete(id) }
                app.waitUntil(5_000) { vm.notes.value.none { it.id == id } && !vm.saving.value }
            }
        }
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
