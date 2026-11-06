package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationsConfigTest {
    @Test
    fun `hide during DND survives config serialization`() {
        val config = AppConfig(notifications = NotificationsConfig(hideDuringDnd = true))
        val restored = AppConfig.fromJson(JSONObject(config.toJson().toString()))
        assertTrue(restored.notifications.hideDuringDnd)
        assertEquals(config.notifications, restored.notifications)
    }

    @Test
    fun `a file from before the setting reads as off`() {
        assertFalse(AppConfig.fromJson(JSONObject("{}")).notifications.hideDuringDnd)
        assertFalse(AppConfig.fromJson(JSONObject("{\"notifications\":{}}")).notifications.hideDuringDnd)
    }
}
