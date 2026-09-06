package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptConfigTest {
    @Test
    fun `persona settings round trip through config json`() {
        val original = ChatGptConfig(
            enabled = true,
            assistantEnabled = true,
            assistantWakeWordEnabled = true,
            assistantOnLeft = true,
            assistantHeightPercent = 82,
            model = "gpt-5.6-sol",
            reasoningEffort = "high",
            botName = "Chotu",
            personaPreset = "deadpan",
            customPersona = "talk like my flatmate",
            userName = "Vaibhav",
        )

        assertEquals(original, ChatGptConfig.fromJson(JSONObject(original.toJson().toString())))
    }

    @Test
    fun `unknown preset falls back to ponshi`() {
        val parsed = ChatGptConfig.fromJson(JSONObject().put("personaPreset", "future-mode"))

        assertEquals("ponshi", parsed.personaPreset)
    }

    @Test
    fun `existing config leaves assistant off and clamps marker position`() {
        assertEquals(false, ChatGptConfig.fromJson(JSONObject("{\"enabled\":true}")).assistantEnabled)
        // An upgrade must not start listening on its own.
        assertEquals(
            false,
            ChatGptConfig.fromJson(JSONObject("{\"enabled\":true,\"assistantEnabled\":true}"))
                .assistantWakeWordEnabled,
        )
        assertEquals(100, ChatGptConfig.fromJson(JSONObject().put("assistantHeightPercent", 900)).assistantHeightPercent)
        assertEquals(0, ChatGptConfig.fromJson(JSONObject().put("assistantHeightPercent", -10)).assistantHeightPercent)
    }
}
