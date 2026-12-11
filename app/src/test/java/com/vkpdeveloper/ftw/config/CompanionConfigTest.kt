package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CompanionConfigTest {
    @Test
    fun `apps turned off for computers survive config serialization`() {
        val companion = CompanionConfig(enabled = true, notifications = true, notificationsOff = listOf("com.bank", "com.whatsapp"))
        val restored = AppConfig.fromJson(JSONObject(AppConfig(companion = companion).toJson().toString()))
        assertEquals(companion, restored.companion)
    }

    @Test
    fun `a file from before app choices sends every app`() {
        val json = """{"companion":{"enabled":true,"notifications":true}}"""
        assertEquals(emptyList<String>(), AppConfig.fromJson(JSONObject(json)).companion?.notificationsOff)
    }

    @Test
    fun `the texts and call history switches survive config serialization`() {
        for (texts in listOf(false, true)) {
            for (callLog in listOf(false, true)) {
                val companion = CompanionConfig(enabled = true, texts = texts, callLog = callLog)
                val restored = AppConfig.fromJson(JSONObject(AppConfig(companion = companion).toJson().toString()))
                assertEquals(companion, restored.companion)
            }
        }
    }

    @Test
    fun `texts and call history start off`() {
        val old = AppConfig.fromJson(JSONObject("""{"companion":{"enabled":true}}""")).companion
        assertEquals(false, old?.texts)
        assertEquals(false, old?.callLog)
        assertFalse(CompanionConfig().texts)
        assertFalse(CompanionConfig().callLog)
    }
}
