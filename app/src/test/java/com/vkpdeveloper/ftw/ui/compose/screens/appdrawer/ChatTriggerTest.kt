package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "ai" shows the chat row instead of opening Gmail on its own (C37). */
class ChatTriggerTest {
    @Test
    fun `ai, chat and the bot name show the chat row`() {
        listOf("ai", "AI ", "chat", "ponshi", "Ponshi", "new", "new c").forEach {
            assertTrue(it, matchesChatGptTrigger(it, "Ponshi"))
        }
    }

    @Test
    fun `other words stay app search`() {
        listOf("a", "air", "gpt", "chatgpt", "pon", "gmail").forEach {
            assertFalse(it, matchesChatGptTrigger(it, "Ponshi"))
        }
    }
}
