package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NowPlayingConfigTest {
    @Test
    fun `now playing choice survives config serialization`() {
        for (on in listOf(false, true)) {
            val original = AppConfig(appearance = AppearanceConfig(nowPlaying = on))
            val restored = AppConfig.fromJson(JSONObject(original.toJson().toString()))

            assertEquals(on, restored.appearance.nowPlaying)
        }
    }

    @Test
    fun `configs from before now playing leave it off`() {
        assertFalse(AppearanceConfig.fromJson(JSONObject("{\"ink\":\"rose\"}")).nowPlaying)
    }
}
