package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Test
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.PersonaOnboardingStage
import com.vkpdeveloper.ftw.chatgpt.PersonaOnboardingUi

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
    fun `composer follows the live onboarding stage`() {
        assertEquals(
            "Name your bot",
            composerPlaceholder(PersonaOnboardingUi(PersonaOnboardingStage.BOT_NAME, ChatGptPersonaPreset.PONSHI)),
        )
        assertEquals(
            "Describe the voice",
            composerPlaceholder(
                PersonaOnboardingUi(
                    PersonaOnboardingStage.VOICE,
                    ChatGptPersonaPreset.CUSTOM,
                    enteringCustomVoice = true,
                ),
            ),
        )
        assertEquals("Message your bot", composerPlaceholder(null))
    }
}
