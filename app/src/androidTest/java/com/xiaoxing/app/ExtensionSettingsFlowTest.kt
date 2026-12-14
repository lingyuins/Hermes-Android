package com.xiaoxing.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class ExtensionSettingsFlowTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun extensionSettingsOpenMcpAndSkillPagesWithoutAConfiguredDashboard() {
        app.onNodeWithContentDescription("设置").performClick()
        app.onNodeWithText("扩展与连接").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("MCP 服务").performScrollTo().performClick()
        app.onNodeWithText("请先连接支持此功能的 Hermes Dashboard。").assertIsDisplayed()
        app.onNodeWithContentDescription("返回").performClick()
        app.onNodeWithText("技能").performScrollTo().performClick()
        app.onNodeWithText("请先连接 Hermes 服务。").assertIsDisplayed()
    }

    @Test fun usagePageRequestsDashboardBeforeShowingStatistics() {
        app.onNodeWithContentDescription("设置").performClick()
        app.onNodeWithText("用量").performScrollTo().performClick()
        app.onNodeWithText("用量统计需要已连接的 Hermes Dashboard。").assertIsDisplayed()
        app.onNodeWithText("运行环境").performClick()
        app.onNodeWithText("添加远端环境").assertIsDisplayed()
    }

    @Test fun diagnosticsRefreshesAndOnlyEnablesSelfCheckForRunningLocalRuntime() {
        app.onNodeWithContentDescription("设置").performClick()
        app.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("诊断日志"))
        app.onNodeWithText("诊断日志").performClick()
        app.onNodeWithText("刷新日志").performClick()
        app.onNodeWithText("运行自检").assertIsNotEnabled()
        app.onNodeWithText("运行环境").performClick()
        app.onNodeWithText("添加远端环境").assertIsDisplayed()
    }
}
