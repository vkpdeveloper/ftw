package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A screen reader reads an answer as one node, in order, with Copy and Share (C24). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationMessageA11yTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun answerIsOneNodeInOrderWithActions() {
        val answer = ChatGptMessageUi(
            id = "a",
            role = ChatGptMessageUi.Role.ASSISTANT,
            text = "You've spent **₹1,30,488** this year.\n\nNovember is at ₹2,154 so far.",
        )
        compose.setContent { FtwTheme { ConversationMessage(answer, onLongPress = {}) } }

        val node = compose.onNodeWithText("November", substring = true).fetchSemanticsNode()
        val config = node.config
        assertEquals(
            listOf("You've spent ₹1,30,488 this year.", "November is at ₹2,154 so far."),
            config[SemanticsProperties.Text].map { it.text },
        )
        assertEquals("Message options", config.getOrNull(SemanticsActions.OnLongClick)?.label)
        assertEquals(listOf("Copy", "Share"), config.getOrNull(SemanticsActions.CustomActions)?.map { it.label })
    }
}
