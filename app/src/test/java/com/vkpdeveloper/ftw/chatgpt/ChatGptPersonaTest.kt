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
            assertTrue(prompt.contains("when a reply has two beats"))
            assertTrue(prompt.contains("never label the flow"))
            assertTrue(prompt.contains("at most one or two concrete suggestions"))
            assertTrue(prompt.contains("Never invent a number, price, deadline"))
            assertTrue(prompt.contains("not a checklist packed into a sentence"))
            assertTrue(prompt.contains("do not help accelerate it"))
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
        assertTrue(lock.contains("every turn"))
        assertTrue(lock.contains("separator is mandatory"))
        assertTrue(lock.contains("No consultant transitions"))
        assertTrue(lock.contains("give exactly one action"))
        assertTrue(lock.contains("Never add a numerical time box"))
        assertTrue(lock.contains("never turn a general suggestion to pause into an invented duration"))
    }

    @Test
    fun `each built in voice has its own anti caricature guardrail`() {
        val expected = mapOf(
            ChatGptPersonaPreset.PONSHI to "forced quirkiness",
            ChatGptPersonaPreset.BESTIE to "at most one slangy",
            ChatGptPersonaPreset.DEADPAN to "no consultant vocabulary",
            ChatGptPersonaPreset.WARM to "Avoid therapy language",
            ChatGptPersonaPreset.PRAGMATIC to "smallest useful next move",
            ChatGptPersonaPreset.UNHINGED to "controlled chaos",
            ChatGptPersonaPreset.PROFESSIONAL to "Do not use jokes, slang, banter",
        )

        expected.forEach { (preset, guardrail) ->
            assertTrue(
                "missing guardrail for ${preset.id}",
                ChatGptPersonaPrompt.render(ChatGptPersona(preset = preset)).contains(guardrail),
            )
        }
    }

    @Test
    fun `blank custom voice uses ponshi for the final voice lock`() {
        val lock = ChatGptPersonaPrompt.lock(ChatGptPersona(preset = ChatGptPersonaPreset.CUSTOM))

        assertTrue(lock.contains("Ponshi voice"))
        assertFalse(lock.contains("Custom voice"))
    }

    @Test
    fun `natural voice requests select the last named voice`() {
        assertEquals(
            ChatGptPersonaPreset.UNHINGED,
            parseChatGptVoiceChoice("Change it to unhinge").preset,
        )
        assertEquals(
            ChatGptPersonaPreset.PROFESSIONAL,
            parseChatGptVoiceChoice("make it formal").preset,
        )
        assertEquals(
            ChatGptPersonaPreset.PRAGMATIC,
            parseChatGptVoiceChoice("less warm, more pragmatic").preset,
        )
        assertTrue(isChatGptVoiceChangeRequest("I want an unhinged voice"))
        assertFalse(isChatGptVoiceChangeRequest("Call me Bestie"))
    }

    @Test
    fun `written voice descriptions become custom directions`() {
        val request = "talk like my older sister"
        val choice = parseChatGptVoiceChoice(request)

        assertEquals(ChatGptPersonaPreset.CUSTOM, choice.preset)
        assertEquals(request, choice.customInstructions)
        assertTrue(isChatGptVoiceChangeRequest(request))
        assertTrue(hasSpecificChatGptVoiceDirection(request))
    }

    @Test
    fun `vague change requests reopen choices without consuming a user name`() {
        val request = "I don't like this, I want to change the personality"

        assertTrue(isChatGptVoiceChangeRequest(request))
        assertFalse(hasSpecificChatGptVoiceDirection(request))
        assertTrue(isChatGptVoiceChangeRequest("I want a different voice"))
        assertFalse(isChatGptVoiceChangeRequest("My name is Vivian"))
        assertFalse(isChatGptVoiceChangeRequest("Call me Voice"))
    }

    @Test
    fun `onboarding conductor stays live and tool free at every stage`() {
        MeetYourBotStage.entries.forEach { stage ->
            val conductor = ChatGptPersonaPrompt.conductor(stage, ChatGptPersona(botName = "Momo"))

            assertTrue(conductor.contains("Momo") || stage != MeetYourBotStage.INTRO)
            assertTrue(conductor.contains("Do not use tools") || conductor.contains("do not use tools"))
        }
        val voice = ChatGptPersonaPrompt.conductor(MeetYourBotStage.VOICE, ChatGptPersona())
        assertTrue(voice.contains("not a preview"))
        assertFalse(voice.contains("tap the same voice again"))
    }
}
