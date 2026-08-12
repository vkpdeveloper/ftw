package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptScreenTest {
    @Test
    fun `new chat uses untitled title`() {
        assertEquals("Untitled Chat", chatHeaderTitle(null))
        assertEquals("Untitled Chat", chatHeaderTitle("   "))
    }

    @Test
    fun `existing chat title is shown`() {
        assertEquals("Plan the week", chatHeaderTitle("  Plan the week  "))
    }

    @Test
    fun `meet your bot always uses its fixed heading`() {
        assertEquals("Meet your bot", chatHeaderTitle("Ponshi", meetYourBot = true))
        assertEquals("Meet your bot", chatHeaderTitle(null, meetYourBot = true))
    }
}
