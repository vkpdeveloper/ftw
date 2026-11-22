package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlanceBarConfigTest {
    @Test
    fun `turning codes off survives config serialization`() {
        val config = AppConfig(glanceBar = GlanceBarConfig(showCodes = false))
        val restored = AppConfig.fromJson(JSONObject(config.toJson().toString()))
        assertFalse(restored.glanceBar.showCodes)
        assertEquals(config.glanceBar, restored.glanceBar)
    }

    @Test
    fun `a file from before the setting shows codes`() {
        assertTrue(AppConfig.fromJson(JSONObject("{}")).glanceBar.showCodes)
        assertTrue(AppConfig.fromJson(JSONObject("""{"glanceBar":{"showBattery":false}}""")).glanceBar.showCodes)
    }
}
