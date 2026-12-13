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
        app.onNodeWithText("本机 Hermes · Termux 原生版").performScrollTo().assertIsDisplayed()
    }
}
