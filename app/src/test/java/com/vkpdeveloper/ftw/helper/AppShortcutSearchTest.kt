package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Test

class AppShortcutSearchTest {
    private fun shortcut(title: String, pkg: String = "app", promotional: Boolean = false) =
        AppActionHelper.CachedShortcut(
            pkg = pkg,
            id = title,
            title = title,
            labels = listOf(SearchMatcher.Prepared(title)),
            promotional = promotional,
        )

    private fun search(vararg shortcuts: AppActionHelper.CachedShortcut, allowed: (String) -> Boolean = { true }) =
        AppActionHelper.bestShortcuts(shortcuts.toList(), SearchMatcher.Prepared("new"), allowed)
            .map { (shortcut, score) -> shortcut.title to score }

    @Test
    fun `keeps the five best, equal scores in the system's order`() {
        val found = search(
            shortcut("Renewal"),
            shortcut("Newest"),
            shortcut("New tab"),
            shortcut("Settings"),
            shortcut("Brand new"),
            shortcut("News feed"),
            shortcut("New"),
        )
        assertEquals(
            listOf("New" to 100, "New tab" to 97, "Brand new" to 97, "Newest" to 95, "News feed" to 95),
            found,
        )
    }

    @Test
    fun `repeats, offers and switched-off apps take none of the five places`() {
        val found = search(
            shortcut("New tab"),
            shortcut("New tab"),
            shortcut("New tab", pkg = "other"),
            shortcut("New offer", promotional = true),
            shortcut("New", pkg = "off"),
            shortcut("New chat"),
            shortcut("Renewal"),
            shortcut("News feed"),
        ) { it != "off" }
        assertEquals(
            listOf("New tab" to 97, "New tab" to 97, "New chat" to 97, "News feed" to 95, "Renewal" to 72),
            found,
        )
    }
}
