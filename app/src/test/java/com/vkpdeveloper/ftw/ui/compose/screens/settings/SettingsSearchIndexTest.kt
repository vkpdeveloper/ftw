package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A plain Application: the app's own one starts background work on create.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SettingsSearchIndexTest {
    @Test
    fun `a name finds its row first`() {
        assertEquals("Font", SettingsSearchIndex.find("font").first().label)
        assertEquals(SettingsPane.APPEARANCE, SettingsSearchIndex.find("font").first().pane)
    }

    @Test
    fun `keywords find rows named otherwise`() {
        assertEquals("Ink", SettingsSearchIndex.find("text colour").first().label)
        assertEquals(SettingsPane.FOCUS, SettingsSearchIndex.find("deep mode").first().pane)
        assertTrue(SettingsSearchIndex.find("analytics").any { it.label == "Share anonymous usage" })
        assertTrue(SettingsSearchIndex.find("read aloud").any { it.label == "Speak answers" })
    }

    @Test
    fun `blank or unknown text finds nothing`() {
        assertTrue(SettingsSearchIndex.find("").isEmpty())
        assertTrue(SettingsSearchIndex.find("   ").isEmpty())
        assertTrue(SettingsSearchIndex.find("qqxz").isEmpty())
    }
}
