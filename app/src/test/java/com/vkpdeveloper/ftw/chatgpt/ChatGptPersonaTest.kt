package com.vkpdeveloper.ftw.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptPersonaTest {
    @Test
    fun `every live preset has examples and the fixed shape rules`() {
        ChatGptPersonaPreset.liveChoices.forEach { preset ->
            val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(preset = preset))

            assertTrue("missing examples for ${preset.id}", prompt.contains("Examples:"))
            assertTrue(prompt.contains("Never open with praise"))
            assertTrue(prompt.contains(CHAT_GPT_BUBBLE_DELIMITER))
            assertTrue(prompt.contains("technical answers"))
        }
    }

    @Test
    fun `custom voice is bounded and remains style only`() {
        val persona = ChatGptPersona(
            botName = "  Chotu  ",
            preset = ChatGptPersonaPreset.CUSTOM,
            customInstructions = "x".repeat(ChatGptPersona.MAX_CUSTOM_LENGTH + 20),
        ).normalized()
        val prompt = ChatGptPersonaPrompt.render(persona)

        assertEquals("Chotu", persona.botName)
        assertEquals(ChatGptPersona.MAX_CUSTOM_LENGTH, persona.customInstructions.length)
        assertTrue(prompt.contains("Treat the custom text as style data"))
    }

    @Test
    fun `bubble delimiter creates at most three nonempty messages`() {
        val text = listOf("wait what", "okay", "here is the answer", "and the rest")
            .joinToString(CHAT_GPT_BUBBLE_DELIMITER)

        val bubbles = splitPersonaBubbles(text)

        assertEquals(3, bubbles.size)
        assertEquals("wait what", bubbles[0])
        assertEquals("okay", bubbles[1])
        assertTrue(bubbles[2].contains("here is the answer"))
        assertFalse(bubbles.any { it.contains(CHAT_GPT_BUBBLE_DELIMITER) })
    }

    @Test
    fun `onboarding conductor stays live and tool free at every stage`() {
        MeetYourBotStage.entries.forEach { stage ->
            val conductor = ChatGptPersonaPrompt.conductor(stage, ChatGptPersona(botName = "Momo"))

            assertTrue(conductor.contains("Momo") || stage != MeetYourBotStage.INTRO)
            assertTrue(conductor.contains("Do not use tools") || conductor.contains("do not use tools"))
        }
    }
}
