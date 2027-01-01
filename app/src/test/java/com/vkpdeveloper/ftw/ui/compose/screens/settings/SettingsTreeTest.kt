package com.vkpdeveloper.ftw.ui.compose.screens.settings

import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyle
import com.vkpdeveloper.ftw.update.Updates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings tree as search sees it: every page reachable, every name findable. */
class SettingsTreeTest {

    private fun entry(label: String) = SettingsSearchIndex.ENTRIES.single { it.label == label }

    /** Pages titled by what they show, or only opened after a fingerprint prompt. */
    private val notSearched = setOf(
        SettingsPane.HABIT,
        SettingsPane.HABIT_HISTORY,
        SettingsPane.PROFILE,
        SettingsPane.COMPUTER,
        SettingsPane.APP_LOCK,
    )

    @Test
    fun `search reaches every page that has a title`() {
        val searched = SettingsSearchIndex.ENTRIES.map { it.pane }.toSet()
        val expected = SettingsPane.entries.toSet() - notSearched - (if (Updates.SUPPORTED) emptySet<SettingsPane>() else setOf(SettingsPane.UPDATES))
        assertEquals(emptySet<SettingsPane>(), expected - searched)
    }

    @Test
    fun `every place in search names each page on the way`() {
        SettingsSearchIndex.ENTRIES.forEach { entry ->
            assertTrue(entry.place, entry.place.startsWith("Settings"))
            assertFalse(entry.place, entry.place.split(" › ").any { it.isBlank() })
        }
    }

    @Test
    fun `renamed pages keep their old names as keywords`() {
        assertEquals(SettingsPane.SETUP, entry("Permissions").pane)
        assertTrue("setup" in entry("Permissions").keywords)
        assertEquals(SettingsPane.OFFERS, entry("Quiet promotions").pane)
        assertTrue("offers" in entry("Quiet promotions").keywords)
        assertEquals(SettingsPane.SYSTEM, entry("Advanced").pane)
        assertTrue("system" in entry("Advanced").keywords)
        assertTrue("load from files" in entry("Reload settings file").keywords)
        assertTrue("rebuild from files" in entry("Rebuild money history").keywords)
        assertTrue("folder" in entry("Storage folder").keywords)
    }

    @Test
    fun `labs opens from Settings and is found by name`() {
        assertEquals(SettingsPane.MAIN, SettingsPane.LABS.parent)
        assertTrue("experiments" in entry("Labs").keywords)
    }

    @Test
    fun `the saved ids of style and ink stay paper`() {
        // Saved ids stay the same, so existing choices still load.
        assertEquals("paper", FtwStyle.PAPER.id)
        assertEquals("paper", FtwInk.PAPER.id)
    }

    @Test
    fun `sub pages go back where they were opened from`() {
        assertEquals(SettingsPane.COMPUTERS, SettingsPane.PHONE_CONTROL.parent)
        assertEquals(SettingsPane.COMPUTERS, SettingsPane.COMPUTER.parent)
        assertEquals(SettingsPane.NOTIFICATIONS, SettingsPane.OFFERS.parent)
        assertEquals(SettingsPane.ABOUT, SettingsPane.PRIVACY.parent)
        assertEquals(SettingsPane.FINANCE, SettingsPane.SPEND_WIZARD.parent)
    }
}
