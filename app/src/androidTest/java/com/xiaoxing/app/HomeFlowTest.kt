package com.xiaoxing.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class HomeFlowTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun closeIdeasRestoresTodayAndItsActions() {
        app.onNode(hasText("Today") and hasClickAction()).performClick()
        app.onNodeWithText("灵感").performClick()
        app.onNodeWithText("为你推荐").assertIsDisplayed()
        app.onNodeWithContentDescription("关闭灵感").performClick()
        app.onNode(hasText("Today") and isSelected()).assertIsDisplayed()
        app.onNodeWithText("添加").performScrollTo().performClick()
        app.onNodeWithText("添加内容").assertIsDisplayed()
        app.onNodeWithContentDescription("返回").performClick()
        app.onNode(hasText("Today") and isSelected()).assertIsDisplayed()
    }

    @Test fun pickingAnIdeaOnlyFillsTheDraft() {
        app.onNodeWithText("灵感").performClick()
        app.onNodeWithText("一起深入研究一个行业").performScrollTo().performClick()
        app.onNode(hasText("四周的研究计划", substring = true) and hasSetTextAction()).assertIsDisplayed()
        app.onNode(hasText("聊天") and isSelected()).assertIsDisplayed()
    }
}
