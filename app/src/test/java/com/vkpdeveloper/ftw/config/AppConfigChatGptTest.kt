package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AppConfigChatGptTest {
    @Test
    fun `persona configuration round trips through config json`() {
        val original = ChatGptConfig(
            enabled = true,
            model = "gpt-5.6-sol",
            reasoningEffort = "high",
            botName = "Chotu",
            persona = "deadpan",
            customPersona = "talk like my flatmate",
            userName = "Vaibhav",
        )

        assertEquals(original, ChatGptConfig.fromJson(original.toJson()))
    }

    @Test
    fun `invalid persona values fall back safely`() {
        val parsed = ChatGptConfig.fromJson(
            JSONObject()
                .put("botName", "")
                .put("persona", "unknown"),
        )

        assertEquals("Ponshi", parsed.botName)
        assertEquals("ponshi", parsed.persona)
    }
}
