package com.xiaoxing.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.xiaoxing.app.hermes.TermuxRuntime
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class LocalRuntimePageTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun missingTermuxShowsDismissibleErrorInsteadOfCrashing() {
        assumeFalse("Requires a device without Termux", TermuxRuntime.installed(app.activity))
        app.onNodeWithText("⚙").performClick()
        app.onNodeWithText("配置 Hermes 服务").performScrollTo().performClick()
        // Reuse a saved local environment on repeated runs; do not delete user settings.
        if (app.onAllNodesWithText("Termux 本机运行").fetchSemanticsNodes().isEmpty()) {
            app.onNodeWithText("添加本机环境").performScrollTo().performClick()
            app.onNodeWithText("保存环境", useUnmergedTree = true).performScrollTo().performClick()
        }
        app.onNode(hasScrollAction()).performScrollToNode(hasText("下载并启动本机 Hermes"))
        app.onNodeWithText("下载并启动本机 Hermes", useUnmergedTree = true).performClick()
        app.onNode(hasText("未检测到标准 Termux", substring = true)).assertIsDisplayed()
        app.onNodeWithText("知道了", useUnmergedTree = true).performClick()
        app.onNode(hasText("未检测到标准 Termux", substring = true)).assertDoesNotExist()
        app.onNodeWithText("下载并启动本机 Hermes", useUnmergedTree = true).assertIsDisplayed()
    }
}
