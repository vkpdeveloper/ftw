package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLockConfigTest {
    @Test
    fun `app lock survives config serialization`() {
        val appLock = AppLockConfig(enabled = true, packages = listOf("com.google.android.apps.photos", "com.whatsapp"))
        val restored = AppConfig.fromJson(JSONObject(AppConfig(appLock = appLock).toJson().toString()))
        assertEquals(appLock, restored.appLock)
    }

    @Test
    fun `a file from before app lock leaves it alone instead of turning it off`() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).appLock)
        assertEquals(false, JSONObject(AppConfig().toJson().toString()).has("appLock"))
    }

    @Test
    fun `hand-edited package lists are cleaned`() {
        val json = """{"appLock":{"enabled":true,"packages":["com.whatsapp","","com.bank","com.whatsapp"]}}"""
        assertEquals(
            AppLockConfig(enabled = true, packages = listOf("com.bank", "com.whatsapp")),
            AppConfig.fromJson(JSONObject(json)).appLock,
        )
    }
}
