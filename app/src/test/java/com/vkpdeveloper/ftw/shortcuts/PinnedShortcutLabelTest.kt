package com.vkpdeveloper.ftw.shortcuts

import android.app.Application
import android.content.pm.ShortcutInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PinnedShortcutLabelTest {
    private fun shortcut(short: String, long: String? = null) =
        ShortcutInfo.Builder(ApplicationProvider.getApplicationContext(), "id")
            .setShortLabel(short)
            .apply { if (long != null) setLongLabel(long) }
            .build()

    @Test
    fun `prefers the full name over a cut-off short one`() {
        assertEquals("Alex Starred", PinnedShortcuts.labelOf(shortcut("Alex Starre…", "Alex Starred")))
    }

    @Test
    fun `falls back to the short name`() {
        assertEquals("Ant Mascot", PinnedShortcuts.labelOf(shortcut("Ant Mascot", " ")))
        assertEquals("Ant Mascot", PinnedShortcuts.labelOf(shortcut("Ant Mascot")))
    }
}
