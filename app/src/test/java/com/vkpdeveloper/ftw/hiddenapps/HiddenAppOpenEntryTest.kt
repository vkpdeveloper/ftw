package com.vkpdeveloper.ftw.hiddenapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HiddenAppOpenEntryTest {
    @Test
    fun `journal entry preserves app identity and exact reason`() {
        val reason = "I need to post a photo for my family today"
        val json = HiddenAppOpenEntry(
            openedAt = "2026-08-18T12:30:00+05:30",
            appName = "Instagram",
            packageName = "com.instagram.android",
            activityClassName = "com.instagram.mainactivity.InstagramMainActivity",
            user = "UserHandle{0}",
            reason = reason,
        ).toJson()

        assertEquals("2026-08-18T12:30:00+05:30", json.getString("openedAt"))
        assertEquals("Instagram", json.getString("appName"))
        assertEquals("com.instagram.android", json.getString("packageName"))
        assertEquals("com.instagram.mainactivity.InstagramMainActivity", json.getString("activityClassName"))
        assertEquals("UserHandle{0}", json.getString("user"))
        assertEquals(reason, json.getString("reason"))
    }

    @Test
    fun `journal entry omits an unknown activity class`() {
        val json = HiddenAppOpenEntry(
            openedAt = "2026-08-18T12:30:00+05:30",
            appName = "Instagram",
            packageName = "com.instagram.android",
            activityClassName = null,
            user = "UserHandle{0}",
            reason = "I need to post a photo for my family today",
        ).toJson()

        assertFalse(json.has("activityClassName"))
    }
}
