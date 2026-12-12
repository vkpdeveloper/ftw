package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenMirrorHiddenTest {
    @Test
    fun `a screen that is on and shown needs no reason`() {
        assertNull(ScreenMirror.hiddenReason(interactive = true, contentVisible = true, appLock = false))
    }

    @Test
    fun `a screen that is off says so before anything else`() {
        assertEquals(ScreenMirror.HIDDEN_OFF, ScreenMirror.hiddenReason(interactive = false, contentVisible = false, appLock = true))
        assertEquals(ScreenMirror.HIDDEN_OFF, ScreenMirror.hiddenReason(interactive = false, contentVisible = true, appLock = false))
    }

    @Test
    fun `the app lock screen is named over a share of one app`() {
        assertEquals(ScreenMirror.HIDDEN_APP_LOCK, ScreenMirror.hiddenReason(interactive = true, contentVisible = false, appLock = true))
        assertEquals(ScreenMirror.HIDDEN_APP_LOCK, ScreenMirror.hiddenReason(interactive = true, contentVisible = true, appLock = true))
    }

    @Test
    fun `a shared app off the screen says only one app is shared`() {
        assertEquals(ScreenMirror.HIDDEN_ONE_APP, ScreenMirror.hiddenReason(interactive = true, contentVisible = false, appLock = false))
    }

    @Test
    fun `reasons on the wire stay as the protocol names them`() {
        assertEquals("off", ScreenMirror.HIDDEN_OFF)
        assertEquals("one_app", ScreenMirror.HIDDEN_ONE_APP)
        assertEquals("app_lock", ScreenMirror.HIDDEN_APP_LOCK)
    }
}
