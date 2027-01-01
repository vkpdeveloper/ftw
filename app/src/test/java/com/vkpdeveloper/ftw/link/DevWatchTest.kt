package com.vkpdeveloper.ftw.link

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevWatchTest {
    @Test
    fun `windows that change are always looked at, whoever they are from`() {
        for (type in listOf(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
            assertTrue(DevWatch.looksOn(type, own = false, seen = false))
            assertTrue(DevWatch.looksOn(type, own = false, seen = true))
        }
    }

    @Test
    fun `what changes inside a window counts only until the app was seen`() {
        for (type in listOf(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            assertTrue(DevWatch.looksOn(type, own = true, seen = false))
            assertFalse(DevWatch.looksOn(type, own = true, seen = true))
            assertFalse(DevWatch.looksOn(type, own = false, seen = false))
        }
    }
}
