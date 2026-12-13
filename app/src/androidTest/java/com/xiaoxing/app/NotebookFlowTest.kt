package com.xiaoxing.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class NotebookFlowTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun createMemorySearchAndDelete() {
        app.onNode(hasText("记忆") and hasClickAction()).performClick()
        app.onNodeWithText("添加第一条记忆").performScrollTo().performClick()
        app.onAllNodes(hasSetTextAction())[0].performTextInput("回归验证记忆")
        app.onAllNodes(hasSetTextAction())[1].performTextInput("喜欢安静的早晨")
        app.activityRule.scenario.recreate()
        app.onNodeWithText("回归验证记忆").assertIsDisplayed()
        app.onNodeWithText("喜欢安静的早晨").assertIsDisplayed()
        app.onNodeWithText("保存", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5000) { app.onAllNodesWithText("回归验证记忆").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("回归验证记忆").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("展开全文", useUnmergedTree = true).performScrollTo().performClick()
        app.onNodeWithText("喜欢安静的早晨").assertIsDisplayed()
        app.onNodeWithText("删除", useUnmergedTree = true).performClick()
        app.onNodeWithText("确认删除", useUnmergedTree = true).performScrollTo().performClick()
        app.waitUntil(5000) { app.onAllNodesWithText("回归验证记忆").fetchSemanticsNodes().isEmpty() }
    }
}
