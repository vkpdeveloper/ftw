package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppearanceConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AiSettingsChangesTest {
    private val current = AppConfig(appearance = AppearanceConfig(theme = "dark", nowPlaying = false))

    private fun changes(vararg pairs: Pair<String, String>) =
        JSONArray(pairs.map { (path, value) -> JSONObject().put("path", path).put("value", value) })

    @Test
    fun `a change shows old and new, applies, and undoes back`() {
        val plan = AiSettingsChanges.plan(current, changes("appearance.theme" to "\"light\"", "appearance.nowPlaying" to "true"))
        assertEquals(listOf("Appearance, theme: dark → light", "Appearance, now playing: off → on"), plan.lines)
        val applied = AppConfig.fromJson(plan.next)
        assertEquals("light", applied.appearance.theme)
        assertTrue(applied.appearance.nowPlaying)

        val back = AppConfig.fromJson(AiSettingsChanges.plan(applied, plan.undo).next)
        assertEquals(current.appearance, back.appearance)
    }

    @Test
    fun `app lock, AI's own settings and the account are out of reach`() {
        val lock = assertThrows(AiSettingsChanges.Rejected::class.java) {
            AiSettingsChanges.plan(current, changes("appLock.enabled" to "false"))
        }
        assertEquals(AiSettingsChanges.APP_LOCK_MESSAGE, lock.message)
        listOf("ai.mode", "chatGpt.enabled", "profiles.x").forEach { path ->
            assertThrows(AiSettingsChanges.Rejected::class.java) { AiSettingsChanges.plan(current, changes(path to "\"on\"")) }
        }
        assertFalse(AiSettingsChanges.readable(current).has("chatGpt"))
    }

    @Test
    fun `made up settings and wrong kinds are refused`() {
        assertThrows(AiSettingsChanges.Rejected::class.java) { AiSettingsChanges.plan(current, changes("appearance.sparkles" to "true")) }
        assertThrows(AiSettingsChanges.Rejected::class.java) { AiSettingsChanges.plan(current, changes("appearance.nowPlaying" to "\"yes\"")) }
        assertThrows(AiSettingsChanges.Rejected::class.java) { AiSettingsChanges.plan(current, changes("appearance.theme" to "\"dark\"")) }
    }
}
