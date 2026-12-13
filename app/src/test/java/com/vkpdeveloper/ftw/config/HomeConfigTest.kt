package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeConfigTest {
    @Test
    fun `screen time choice survives config serialization`() {
        for (enabled in listOf(false, true)) {
            val original = AppConfig(home = HomeConfig(screenTimeEnabled = enabled))
            val restored = AppConfig.fromJson(JSONObject(original.toJson().toString()))

            assertEquals(enabled, restored.home.screenTimeEnabled)
        }
    }

    @Test
    fun `existing configs preserve permission based screen time visibility`() {
        assertTrue(HomeConfig.fromJson(null).screenTimeEnabled)
        assertTrue(HomeConfig.fromJson(JSONObject("{\"appsNum\":6}")).screenTimeEnabled)
    }

    @Test
    fun `time line is on unless the status bar already shows the time`() {
        assertTrue(HomeConfig.fromJson(null).timeLine)
        assertTrue(HomeConfig.fromJson(JSONObject("{\"appsNum\":6}")).timeLine)
        assertFalse(HomeConfig.fromJson(JSONObject("{\"showStatusBar\":true}")).timeLine)
        assertTrue(HomeConfig.fromJson(JSONObject("{\"showStatusBar\":true,\"timeLine\":true}")).timeLine)
    }

    @Test
    fun `time line choice survives config serialization`() {
        for (on in listOf(false, true)) {
            val restored = AppConfig.fromJson(JSONObject(AppConfig(home = HomeConfig(timeLine = on)).toJson().toString()))
            assertEquals(on, restored.home.timeLine)
        }
    }
}
