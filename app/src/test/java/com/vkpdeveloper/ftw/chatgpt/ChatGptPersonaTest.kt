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
            assertTrue(prompt.contains("Never open with praise"))
            assertTrue(prompt.contains(CHAT_GPT_BUBBLE_DELIMITER))
            assertTrue(prompt.contains("when a reply has two beats"))
            assertTrue(prompt.contains("never label the flow"))
            assertTrue(prompt.contains("at most one or two concrete suggestions"))
            assertTrue(prompt.contains("Never invent a number, price, deadline"))
            assertTrue(prompt.contains("not a checklist packed into a sentence"))
            assertTrue(prompt.contains("do not help accelerate it"))
            assertTrue(prompt.contains("technical answers"))
            assertTrue(prompt.contains("Never use an em dash"))
        }
    }

    @Test
    fun `em dash ban is repeated in the final voice lock`() {
        val lock = ChatGptPersonaPrompt.lock(ChatGptPersona())

        assertTrue(lock.contains("Em dashes and en dashes are banned"))
        assertTrue(lock.contains("no exceptions"))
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
            ChatGptPersonaPreset.BESTIE to "never sound like a brand imitating a teenager",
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
    fun `birth year parses from years and ages and rejects noise`() {
        assertEquals(2008, parseChatGptBirthYear("2008", 2026))
        assertEquals(2007, parseChatGptBirthYear("13 aug 2007", 2026))
        assertEquals(2008, parseChatGptBirthYear("i'm 18", 2026))
        assertEquals(1976, parseChatGptBirthYear("50 years old", 2026))
        assertEquals(null, parseChatGptBirthYear("rather not say", 2026))
        assertEquals(null, parseChatGptBirthYear("7", 2026))
        assertEquals(null, parseChatGptBirthYear("", 2026))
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

        // Every band keeps the shared guardrail: age tunes wording, not substance.
        listOf(2010, 2004, 1990, 1970, 1950).forEach { year ->
            assertTrue(prompt(year).contains("Facts, care, and completeness never change with age"))
            assertTrue(prompt(year).contains("Never mention their age"))
        }
    }

    @Test
    fun `under thirties get a concrete slang vocabulary, not an abstract instruction`() {
        val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = 2004), NOW_2026)

        listOf("frfr", "ngl", "tbh", "yk", "rn", "lowkey").forEach { term ->
            assertTrue("missing $term", prompt.contains(term))
        }
        // Placement and rate are what stop it reading as a costume.
        assertTrue(prompt.contains("mid-sentence or trailing"))
        assertTrue(prompt.contains("one or two of these per reply"))
        assertTrue(prompt.contains("Match their level"))
    }

    @Test
    fun `slang is taught with contrastive sentence pairs, not just a word list`() {
        val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = 2004), NOW_2026)

        // Enough pairs to generalize from, and each failure is named rather than
        // just shown, so the rule survives sentences that are not in the list.
        assertTrue(prompt.split("\nBad:").size - 1 >= 8)
        assertTrue(prompt.split("\nGood:").size - 1 >= 8)
        assertTrue(prompt.contains("three terms stacked as decoration"))
        assertTrue(prompt.contains("slang leaking into a technical answer"))
        assertTrue(prompt.contains("slang used to avoid answering"))
        // The pairs must not become catchphrases.
        assertTrue(prompt.contains("teach sentence shape, not lines to reuse"))
    }

    @Test
    fun `millennial pairs target borrowed vocabulary rather than stacking`() {
        val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = 1990), NOW_2026)

        assertTrue(prompt.split("\nBad:").size - 1 >= 4)
        assertTrue(prompt.contains("reads as costume at this age"))
        assertTrue(prompt.contains("canned service closer"))
        assertTrue(prompt.contains("teach sentence shape, not lines to reuse"))
    }

    @Test
    fun `dated slang is explicitly excluded`() {
        val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = 2004), NOW_2026)

        listOf("lit", "on fleek", "yeet", "bussin").forEach { term ->
            assertTrue("should exclude $term", prompt.contains("\"$term\""))
        }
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
        assertTrue(young.contains("Never stack them at the front"))
        assertTrue(millennial.contains("reads as costume"))
        assertFalse(millennial.contains("frfr"))
        assertFalse(unknownAge.contains("frfr"))
    }

    @Test
    fun `slang never reaches technical output`() {
        listOf(2004, 1990).forEach { year ->
            val prompt = ChatGptPersonaPrompt.render(ChatGptPersona(birthYear = year), NOW_2026)
            assertTrue(prompt.contains("never touches technical accuracy"))
        }
    }

    @Test
    fun `persona json round trips the birth year and drops invalid ones`() {
        val persona = ChatGptPersona(birthYear = 2001)
        assertEquals(2001, ChatGptPersona.fromJson(persona.toJson()).birthYear)
        assertEquals(0, ChatGptPersona(birthYear = 12).normalized().birthYear)
        assertEquals(0, ChatGptPersona.fromJson(ChatGptPersona().toJson()).birthYear)
    }

    @Test
    fun `user age conductor offers skip and never explains itself`() {
        val conductor = ChatGptPersonaPrompt.conductor(MeetYourBotStage.USER_AGE, ChatGptPersona())

        assertTrue(conductor.contains("when they were born"))
        assertTrue(conductor.contains("skip"))
        assertTrue(conductor.contains("Do not use tools"))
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
