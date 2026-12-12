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
}
