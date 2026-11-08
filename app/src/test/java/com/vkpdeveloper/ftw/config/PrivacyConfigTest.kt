package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivacyConfigTest {
    @Test
    fun fileWithoutTheSwitchLeavesItAlone() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).privacy)
    }

    @Test
    fun offSurvivesTheFile() {
        val json = AppConfig(privacy = PrivacyConfig(shareUsage = false)).toJson().toString()
        assertEquals(false, AppConfig.fromJson(JSONObject(json)).privacy?.shareUsage)
    }
}
