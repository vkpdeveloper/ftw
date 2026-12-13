package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptScreenTest {
    @Test
    fun `an empty chat shows no title`() {
        assertEquals("", chatHeaderTitle(null))
        assertEquals("", chatHeaderTitle("   "))
    }

    @Test
    fun `existing chat title is shown`() {
        assertEquals("Plan the week", chatHeaderTitle("  Plan the week  "))
    }

    @Test
    fun `meet your bot is headed with the bot's name`() {
        assertEquals("Meet Ponshi", chatHeaderTitle("Plan the week", meetYourBot = true))
        assertEquals("Meet Ponshi", chatHeaderTitle(null, meetYourBot = true))
        assertEquals("Meet Juno", chatHeaderTitle(null, meetYourBot = true, botName = "Juno"))
    }
}
