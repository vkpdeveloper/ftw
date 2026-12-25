package com.vkpdeveloper.ftw.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW_2026 = 1_770_000_000_000L // early 2026 in any timezone

class ChatGptPersonaTest {
    @Test
    fun `every live preset has examples and the fixed shape rules`() {
        ChatGptPersonaPreset.liveChoices.forEach { preset ->
            val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(preset = preset))

            assertTrue("missing examples for ${preset.id}", prompt.contains("Examples:"))
            assertTrue(prompt.contains(CHAT_GPT_BUBBLE_DELIMITER))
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
    fun `paragraphs stay in one message without an explicit delimiter`() {
        val text = "okay, rude.\n\nclose the tab and finish the thing you already started."

        assertEquals(listOf(text), splitPersonaBubbles(text))
    }

    @Test
    fun `structured and long answers stay in one message without a delimiter`() {
        val list = "Here is the plan:\n\n1. Ship the existing project\n2. Ignore the new domain"
        val long = "first paragraph ".repeat(25) + "\n\n" + "second paragraph ".repeat(25)

        assertEquals(1, splitPersonaBubbles(list).size)
        assertEquals(1, splitPersonaBubbles(long).size)
    }

    @Test
    fun `stream creates bubbles as soon as the delimiter arrives`() {
        assertEquals(listOf("wait"), streamPersonaBubbles("wait<|ftw_"))
        assertEquals(listOf("wait", ""), streamPersonaBubbles("wait$CHAT_GPT_BUBBLE_DELIMITER"))
        assertEquals(listOf("wait", "what"), streamPersonaBubbles("wait${CHAT_GPT_BUBBLE_DELIMITER}what"))
    }

    @Test
    fun `final voice lock repeats the selected identity`() {
        val lock = ChatGptPersonaPrompt.lock(
            ChatGptPersona(botName = "Momo", preset = ChatGptPersonaPreset.DEADPAN),
        )

        assertTrue(lock.contains("Momo"))
        assertTrue(lock.contains("Deadpan"))
    }

    @Test
    fun `blank custom voice uses ponshi for the final voice lock`() {
        val lock = ChatGptPersonaPrompt.lock(ChatGptPersona(preset = ChatGptPersonaPreset.CUSTOM))

        assertTrue(lock.contains("Ponshi voice"))
        assertFalse(lock.contains("Custom voice"))
    }

    @Test
    fun `age register renders per band and stays out of the prompt when unknown`() {
        val now2026 = 1_770_000_000_000L // early 2026 in any timezone
        fun prompt(birthYear: Int) = ChatGptPersonaPrompt.render(
            ChatGptPersona(birthYear = birthYear),
            now2026,
        )

        assertFalse(prompt(0).contains("Age register:"))

        val teen = prompt(2010)
        assertTrue(teen.contains("Age register:"))
        assertTrue(teen.contains("teenager"))

        assertTrue(prompt(2004).contains("gen z"))
        assertTrue(prompt(1990).contains("millennial"))
        assertTrue(prompt(1970).contains("gen x"))
        assertTrue(prompt(1950).contains("older adult"))
    }

    @Test
    fun `under thirties get a concrete slang vocabulary, not an abstract instruction`() {
        val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = 2004), NOW_2026)

        assertTrue(prompt.contains("frfr"))
    }

    @Test
    fun `millennials get their own register and never gen z vocabulary`() {
        val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = 1990), NOW_2026)

        assertTrue(prompt.contains("not gonna lie"))
        assertTrue(prompt.contains("Skip gen z vocabulary entirely"))
    }

    @Test
    fun `professional voice outranks the age register`() {
        val prompt = ChatGptPersonaPrompt.render(
            ChatGptPersona(preset = ChatGptPersonaPreset.PROFESSIONAL, birthYear = 2004),
            NOW_2026,
        )

        assertTrue(prompt.contains("composed voice, which outranks their age"))
        assertFalse(prompt.contains("frfr"))
    }

    @Test
    fun `the voice lock repeats the register so it survives later turns`() {
        val young = ChatGptPersonaPrompt.lock(ChatGptPersona(birthYear = 2004), NOW_2026)
        val millennial = ChatGptPersonaPrompt.lock(ChatGptPersona(birthYear = 1990), NOW_2026)
        val unknownAge = ChatGptPersonaPrompt.lock(ChatGptPersona(), NOW_2026)

        assertTrue(young.contains("frfr"))
        assertTrue(millennial.contains("reads as costume"))
        assertFalse(millennial.contains("frfr"))
        assertFalse(unknownAge.contains("frfr"))
    }

    @Test
    fun `persona json round trips the birth year and drops invalid ones`() {
        val persona = ChatGptPersona(birthYear = 2001)
        assertEquals(2001, ChatGptPersona.fromJson(persona.toJson()).birthYear)
        assertEquals(0, ChatGptPersona(birthYear = 12).normalized().birthYear)
        assertEquals(0, ChatGptPersona.fromJson(ChatGptPersona().toJson()).birthYear)
    }

    @Test
    fun `onboarding conductor uses context and only the setup tool`() {
        MeetYourBotStage.entries.forEach { stage ->
            val conductor = ChatGptPersonaPrompt.conductor(stage, ChatGptPersona(botName = "Momo"))

            assertTrue(conductor.contains("Momo") || stage != MeetYourBotStage.INTRO)
            if (stage == MeetYourBotStage.INTRO || stage == MeetYourBotStage.HANDOFF) {
                assertTrue(conductor.contains("Do not use tools"))
            } else {
                assertTrue(conductor.contains("call update_bot_setup before your visible reply"))
            }
        }
    }
}
