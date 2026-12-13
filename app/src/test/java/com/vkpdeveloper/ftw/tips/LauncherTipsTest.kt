package com.vkpdeveloper.ftw.tips

import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherTipsTest {

    @Test
    fun `every tip id is unique`() {
        val ids = LauncherTips.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `no tip uses the old Spents name`() {
        LauncherTips.ALL.forEach { tip ->
            assertFalse(tip.id, "spents" in (tip.title + " " + tip.body).lowercase())
        }
    }

    @Test
    fun `no tip calls search the drawer`() {
        LauncherTips.ALL.forEach { tip ->
            assertFalse(tip.id, "drawer" in (tip.title + " " + tip.body).lowercase())
        }
    }

    @Test
    fun `the play build leaves out full only tips`() {
        val shared = LauncherTip("shared", "Shared", "In both builds.")
        val fullOnly = LauncherTip("full", "Full", "Only in the full build.", fullOnly = true)
        val tips = listOf(shared, fullOnly)

        assertEquals(listOf(shared), LauncherTips.forBuild(tips, full = false))
        assertEquals(tips, LauncherTips.forBuild(tips, full = true))
        assertTrue(LauncherTips.forBuild(LauncherTips.ALL, full = false).none { it.fullOnly })
        assertEquals(LauncherTips.ALL, LauncherTips.forBuild(LauncherTips.ALL, full = true))
    }

    @Test
    fun `every Settings path in a tip is one search knows`() {
        val known = SettingsSearchIndex.ENTRIES.flatMap { listOf(it.place, it.place + " › " + it.label) }.toSet()
        LauncherTips.ALL.forEach { tip ->
            var at = tip.body.indexOf("Settings")
            while (at >= 0) {
                val path = known.filter { tip.body.startsWith(it, at) }.maxByOrNull { it.length }
                assertNotNull("${tip.id}: ${tip.body.substring(at)}", path)
                val rest = tip.body.substring(at + path!!.length)
                assertFalse("${tip.id}: unknown page after $path", rest.startsWith(" ›"))
                at = tip.body.indexOf("Settings", at + path.length)
            }
        }
    }
}
