package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.CompanionConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionClipboardConfigTest {
    @Test
    fun `the clipboard switch survives config serialization`() {
        for (on in listOf(false, true)) {
            val original = AppConfig(companion = CompanionConfig(enabled = true, clipboard = on))
            val restored = AppConfig.fromJson(JSONObject(original.toJson().toString()))

            assertEquals(on, restored.companion?.clipboard)
        }
    }

    @Test
    fun `configs from before the switch keep sharing copies`() {
        assertTrue(CompanionConfig.fromJson(JSONObject("{\"enabled\":true}")).clipboard)
    }
}
