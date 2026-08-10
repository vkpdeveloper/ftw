package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerQueryClassifierTest {
    @Test
    fun `recognizes questions and chat instructions`() {
        assertTrue(DrawerQueryClassifier.isConversationalPrompt("What can I do?"))
        assertTrue(DrawerQueryClassifier.isConversationalPrompt("explain quantum computing"))
        assertTrue(DrawerQueryClassifier.isConversationalPrompt("Give me a simple dinner idea"))
    }

    @Test
    fun `does not treat app names as chat prompts`() {
        assertFalse(DrawerQueryClassifier.isConversationalPrompt("Signal"))
        assertFalse(DrawerQueryClassifier.isConversationalPrompt("Microsoft Authenticator"))
    }

    @Test
    fun `only app-like queries qualify for Play Store search`() {
        assertTrue(DrawerQueryClassifier.looksLikeAppName("Signal Beta"))
        assertFalse(DrawerQueryClassifier.looksLikeAppName("What can I do?"))
        assertFalse(DrawerQueryClassifier.looksLikeAppName("recommend a good focus timer"))
        assertFalse(DrawerQueryClassifier.looksLikeAppName("2 + 2"))
    }
}
