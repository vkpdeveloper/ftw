package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
