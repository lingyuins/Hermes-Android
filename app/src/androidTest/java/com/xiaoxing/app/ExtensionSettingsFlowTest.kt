package com.xiaoxing.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
}
