package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.CompanionConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionCameraConfigTest {
    @Test
    fun `the camera switch survives config serialization`() {
        for (on in listOf(false, true)) {
            val original = AppConfig(companion = CompanionConfig(enabled = true, camera = on))
            val restored = AppConfig.fromJson(JSONObject(original.toJson().toString()))

            assertEquals(on, restored.companion?.camera)
        }
    }

    @Test
    fun `configs from before the switch keep the camera on`() {
        assertTrue(CompanionConfig.fromJson(JSONObject("{\"enabled\":true}")).camera)
        assertTrue(CompanionConfig().camera)
    }
}
