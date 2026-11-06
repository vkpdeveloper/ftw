package com.vkpdeveloper.ftw.ai

import android.app.Application
import android.os.Process
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppearanceConfig
import com.vkpdeveloper.ftw.data.AppModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AiSetupTest {
    private fun app(label: String, pkg: String) = AppModel(label, null, pkg, "$pkg.Main", user = Process.myUserHandle())

    private val apps = listOf(
        app("WhatsApp", "com.whatsapp"),
        app("Maps", "com.google.android.apps.maps"),
        app("Spotify", "com.spotify.music"),
        app("Instagram", "com.instagram.android"),
    )
    private val config = AppConfig(appearance = AppearanceConfig(theme = "dark", nowPlaying = false))

    @Test
    fun `only real, new suggestions become rows`() {
        val answer = """
            Here you go:
            {"essentials": ["com.whatsapp", "com.google.android.apps.maps", "com.spotify.music", "com.made.up"],
             "pause": ["com.instagram.android"],
             "settings": [
               {"path": "appearance.nowPlaying", "value": "true"},
               {"path": "appearance.theme", "value": "\"dark\""},
               {"path": "appLock.enabled", "value": "false"}
             ]}
        """.trimIndent()
        val rows = AiSetup.parse(answer, apps, config, essentials = setOf("com.whatsapp"), paused = emptySet(), canPause = true)
        assertEquals(
            listOf("Essentials: add Maps", "Essentials: add Spotify", "Pause Instagram", "Appearance, now playing: off → on"),
            rows.map { it.line },
        )
    }

    @Test
    fun `no pausing without the service, and Essentials stop at the free slots`() {
        val answer = """{"essentials": ["com.google.android.apps.maps", "com.spotify.music"], "pause": ["com.instagram.android"], "settings": []}"""
        val full = (1..7).map { "pkg$it" }.toSet()
        val rows = AiSetup.parse(answer, apps, config, essentials = full, paused = emptySet(), canPause = false)
        assertEquals(listOf("Essentials: add Maps"), rows.map { it.line })
    }
}
