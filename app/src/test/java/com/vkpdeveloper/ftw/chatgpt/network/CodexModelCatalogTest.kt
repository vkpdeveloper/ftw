package com.vkpdeveloper.ftw.chatgpt.network

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexModelCatalogTest {
    @Test
    fun `new models and their advertised reasoning levels need no app allowlist`() {
        val models = parseCodexModels(JSONObject("""
            {"models":[
                {"slug":"gpt-6-luna","display_name":"GPT-6 Luna","priority":2,
                 "supported_reasoning_levels":["low","high","max"]},
                {"slug":"gpt-6.1-sol","display_name":"GPT-6.1 Sol","priority":1,
                 "supported_reasoning_levels":[{"effort":"low"},{"effort":"xhigh"}],
                 "default_reasoning_level":"low","context_window":1000000},
                {"slug":"future-model","priority":3}
            ]}
        """))

        assertEquals(listOf("gpt-6.1-sol", "gpt-6-luna", "future-model"), models.map { it.id })
        assertEquals(listOf("low", "xhigh"), models.first().supportedReasoningEfforts)
        assertEquals(1000000L, models.first().contextWindow)
        assertEquals(listOf("low", "high", "max"), models[1].supportedReasoningEfforts)
    }

    @Test
    fun `hidden unsupported and duplicate models are excluded`() {
        val models = parseCodexModels(JSONObject("""
            {"models":[
                {"slug":"hidden","visibility":"hide"},
                {"slug":"unsupported","supported_in_api":false},
                {"slug":""},
                {"slug":"available","visibility":"list"},
                {"slug":"available","visibility":"list"}
            ]}
        """))

        assertEquals(listOf("available"), models.map { it.id })
        assertEquals("available", models.single().displayName)
    }
}
