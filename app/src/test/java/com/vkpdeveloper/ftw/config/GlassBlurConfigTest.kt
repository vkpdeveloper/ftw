package com.vkpdeveloper.ftw.config

import com.vkpdeveloper.ftw.ui.compose.theme.GlassBlur
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GlassBlurConfigTest {
    @Test
    fun `every blur choice survives config serialization`() {
        for (blur in GlassBlur.entries) {
            val original = AppConfig(appearance = AppearanceConfig(blur = blur.id))
            val restored = AppConfig.fromJson(JSONObject(original.toJson().toString()))

            assertEquals(blur, GlassBlur.fromId(restored.appearance.blur))
        }
    }

    @Test
    fun `configs from before blur get the default`() {
        val restored = AppearanceConfig.fromJson(JSONObject("{\"style\":\"glass\"}"))
        assertEquals(GlassBlur.DEFAULT, GlassBlur.fromId(restored.blur))
    }

    @Test
    fun `an unknown blur falls back to the default`() {
        assertEquals(GlassBlur.DEFAULT, GlassBlur.fromId("extreme"))
    }
}
