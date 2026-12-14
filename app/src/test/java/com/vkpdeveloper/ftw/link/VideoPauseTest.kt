package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPauseTest {
    @Test
    fun `nothing changes until the computer asks`() {
        val pause = VideoPause()
        assertNull(pause.change())
        assertFalse(pause.paused)
    }

    @Test
    fun `pauses once, then goes on once`() {
        val pause = VideoPause()
        pause.wanted = true
        assertEquals(true, pause.change())
        assertTrue(pause.paused)
        assertNull(pause.change())
        pause.wanted = false
        assertEquals(false, pause.change())
        assertFalse(pause.paused)
        assertNull(pause.change())
    }

    @Test
    fun `a pause and its end between two turns change nothing`() {
        val pause = VideoPause()
        pause.wanted = true
        pause.wanted = false
        assertNull(pause.change())
        assertFalse(pause.paused)
    }

    @Test
    fun `a share taken back after a drop sends again, and a pause asked after it still applies`() {
        val pause = VideoPause()
        pause.wanted = true
        assertEquals(true, pause.change())
        // screen.resume clears what the old window asked; the drain thread starts a new encoder.
        pause.wanted = false
        pause.resumed()
        assertFalse(pause.paused)
        assertNull(pause.change())
        pause.wanted = true
        assertEquals(true, pause.change())
    }

    @Test
    fun `the phone's screen going off pauses too, and only both ending goes on`() {
        val pause = VideoPause()
        pause.screenOff = true
        assertTrue(pause.target)
        assertEquals(true, pause.change())
        // The window hides too while the screen is off: still one pause.
        pause.wanted = true
        assertNull(pause.change())
        pause.screenOff = false
        assertNull(pause.change())
        assertTrue(pause.paused)
        pause.wanted = false
        assertFalse(pause.target)
        assertEquals(false, pause.change())
    }

    @Test
    fun `a share taken back while the screen is off pauses again`() {
        val pause = VideoPause()
        pause.screenOff = true
        assertEquals(true, pause.change())
        pause.resumed()
        assertFalse(pause.paused)
        assertEquals(true, pause.change())
    }
}
