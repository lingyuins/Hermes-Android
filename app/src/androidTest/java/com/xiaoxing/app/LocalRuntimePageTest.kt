package com.xiaoxing.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class LocalRuntimePageTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun localEnvironmentShowsBuiltinRuntimePanel() {
        app.onNodeWithContentDescription("设置").performClick()
        app.onNodeWithText("配置 Hermes 服务").performScrollTo().performClick()
        if (BuildConfig.EMBEDDED_TERMUX) {
            app.onNodeWithText("本机 Hermes · Termux 原生版").performScrollTo().assertIsDisplayed()
            return
        }
        if (app.onAllNodesWithText("本机 Hermes 运行时", substring = true).fetchSemanticsNodes().isEmpty()) {
            app.onNodeWithText("添加本机环境").performScrollTo().performClick()
            app.onNodeWithText("保存环境", useUnmergedTree = true).performScrollTo().performClick()
        }
        app.onNode(hasScrollAction()).performScrollToNode(hasText("本机 Hermes 运行时"))
        app.onNodeWithText("本机 Hermes 运行时", useUnmergedTree = true).assertIsDisplayed()
        app.onNodeWithText("安装并启动", useUnmergedTree = true).assertIsDisplayed()
    }
}
