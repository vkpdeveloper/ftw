package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkLauncher.Screen
import com.vkpdeveloper.ftw.profiles.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkLauncherTest {
    @Test
    fun `screens parse by their wire names and nothing else`() {
        assertEquals(Screen.NOTIFICATIONS, LinkLauncher.parse("notifications"))
        assertEquals(Screen.APPS, LinkLauncher.parse("apps"))
        assertEquals(Screen.SEARCH, LinkLauncher.parse("search"))
        assertEquals(Screen.TASKS, LinkLauncher.parse("tasks"))
        assertEquals(Screen.SETTINGS, LinkLauncher.parse("settings"))
        assertEquals(Screen.DND_ACCESS, LinkLauncher.parse("dnd_access"))
        assertNull(LinkLauncher.parse("quick_settings"))
        assertNull(LinkLauncher.parse("NOTIFICATIONS"))
        assertNull(LinkLauncher.parse(""))
        assertNull(LinkLauncher.parse(null))
    }

    @Test
    fun `home pages name home views and the app list says where the keyboard goes`() {
        assertEquals("NOTIFICATIONS", Screen.NOTIFICATIONS.homeView)
        assertEquals("TASKS", Screen.TASKS.homeView)
        assertEquals("SETTINGS", Screen.SETTINGS.homeView)
        assertNull(Screen.APPS.homeView)
        assertEquals(false, Screen.APPS.keyboard)
        assertEquals(true, Screen.SEARCH.keyboard)
        assertNull(Screen.NOTIFICATIONS.keyboard)
        assertNull(Screen.DND_ACCESS.homeView)
        assertNull(Screen.DND_ACCESS.keyboard)
    }

    @Test
    fun `the home views match the launcher's own`() {
        val views = com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView.entries.map { it.name }
        Screen.entries.mapNotNull { it.homeView }.forEach { assertTrue(it, it in views) }
    }

    @Test
    fun `a profile that hides a page leaves it out`() {
        assertEquals(
            listOf(Screen.NOTIFICATIONS, Screen.APPS, Screen.SEARCH, Screen.TASKS, Screen.SETTINGS),
            LinkLauncher.screens(Profile.ALL_VIEWS),
        )
        assertEquals(listOf(Screen.APPS, Screen.SEARCH, Screen.SETTINGS), LinkLauncher.screens(emptyList()))
        assertEquals(
            listOf(Screen.APPS, Screen.SEARCH, Screen.TASKS, Screen.SETTINGS),
            LinkLauncher.screens(listOf(Profile.VIEW_TASKS)),
        )
    }

    @Test
    fun `opening a hidden page says why`() {
        assertNull(LinkLauncher.offReason(Screen.NOTIFICATIONS, Profile.ALL_VIEWS))
        assertNull(LinkLauncher.offReason(Screen.APPS, emptyList()))
        assertNull(LinkLauncher.offReason(Screen.DND_ACCESS, emptyList()))
        assertEquals("Notifications are off in this profile on the phone", LinkLauncher.offReason(Screen.NOTIFICATIONS, emptyList()))
        assertEquals("Tasks are off in this profile on the phone", LinkLauncher.offReason(Screen.TASKS, listOf(Profile.VIEW_NOTIFICATIONS)))
    }

    @Test
    fun `caps list the pages by wire name and whether do not disturb can change`() {
        val caps = LinkLauncher.caps(listOf(Screen.APPS, Screen.SETTINGS), dndAccess = false)
        val screens = caps.getJSONArray("screens")
        assertEquals(listOf("apps", "settings"), List(screens.length()) { screens.getString(it) })
        assertFalse(caps.getBoolean("dndAccess"))
        assertTrue(LinkLauncher.caps(emptyList(), dndAccess = true).getBoolean("dndAccess"))
    }

    @Test
    fun `the volume steps and sets within its range`() {
        assertEquals(6, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = 1, level = null))
        assertEquals(4, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = -1, level = null))
        assertEquals(15, LinkDevice.volumeTarget(now = 15, min = 0, max = 15, step = 1, level = null))
        assertEquals(1, LinkDevice.volumeTarget(now = 1, min = 1, max = 15, step = -1, level = null))
        assertEquals(15, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = 99, level = null))
        assertEquals(9, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = 1, level = 9))
        assertEquals(15, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = 0, level = 40))
        assertEquals(0, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = 0, level = -3))
        assertEquals(5, LinkDevice.volumeTarget(now = 5, min = 0, max = 15, step = 0, level = null))
        // OnePlus's 0 to 160: a step is a notch (a fifteenth), not one of 160 units the phone puts back.
        assertEquals(150, LinkDevice.volumeTarget(now = 160, min = 0, max = 160, step = -1, level = null))
        assertEquals(160, LinkDevice.volumeTarget(now = 155, min = 0, max = 160, step = 1, level = null))
        assertEquals(80, LinkDevice.volumeTarget(now = 160, min = 0, max = 160, step = 0, level = 80))
        // A stream with no range stays where it is.
        assertEquals(3, LinkDevice.volumeTarget(now = 3, min = 0, max = 0, step = 1, level = null))
    }
}
