package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdatesConfigTest {
    @Test
    fun fileWithoutTheSwitchLeavesItAlone() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).updates)
    }

    @Test
    fun offSurvivesTheFile() {
        val json = AppConfig(updates = UpdatesConfig(checkAutomatically = false)).toJson().toString()
        assertEquals(false, AppConfig.fromJson(JSONObject(json)).updates?.checkAutomatically)
    }

    @Test
    fun onByDefault() {
        assertEquals(true, UpdatesConfig.fromJson(JSONObject("{}")).checkAutomatically)
    }
}
