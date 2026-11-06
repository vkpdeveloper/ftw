package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LifeConfigTest {
    @Test
    fun `life settings survive config serialization`() {
        val life = LifeConfig(
            whatForApps = listOf("com.instagram.android"),
            purposeCheck = mapOf("com.google.android.youtube" to 30),
        )
        val restored = AppConfig.fromJson(JSONObject(AppConfig(life = life).toJson().toString()))

        assertEquals(life, restored.life)
    }

    @Test
    fun `configs from before life read as defaults`() {
        assertEquals(LifeConfig(), AppConfig.fromJson(JSONObject("{\"version\":1}")).life)
        assertEquals(LifeConfig(), LifeConfig.parse("not json"))
    }
}
