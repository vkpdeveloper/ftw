package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptConfigTest {
    @Test
    fun `persona settings round trip through config json`() {
        val original = ChatGptConfig(
            enabled = true,
            model = "gpt-5.6-sol",
            reasoningEffort = "high",
            botName = "Chotu",
            personaPreset = "deadpan",
            customPersona = "talk like my flatmate",
            userName = "Vaibhav",
            speakAnswers = false,
        )

        assertEquals(original, ChatGptConfig.fromJson(JSONObject(original.toJson().toString())))
    }

    @Test
    fun `new advertised reasoning levels survive config round trips`() {
        listOf("max", "ultra").forEach { effort ->
            val original = ChatGptConfig(reasoningEffort = effort)
            assertEquals(original, ChatGptConfig.fromJson(JSONObject(original.toJson().toString())))
        }
    }

    @Test
    fun `unknown preset falls back to ponshi`() {
        val parsed = ChatGptConfig.fromJson(JSONObject().put("personaPreset", "future-mode"))

        assertEquals("ponshi", parsed.personaPreset)
    }

    @Test
    fun `answers are spoken unless turned off`() {
        assertEquals(true, ChatGptConfig.fromJson(JSONObject()).speakAnswers)
    }
}
