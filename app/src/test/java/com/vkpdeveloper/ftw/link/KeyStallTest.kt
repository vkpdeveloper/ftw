package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyStallTest {
    @Test
    fun `a still screen with nothing wanted never starts a new encoder`() {
        val stall = KeyStall()
        stall.output(0, key = true)
        assertFalse(stall.due(10_000, held = false, drained = true))
    }

    @Test
    fun `a key frame asked of an encoder that gives nothing starts a new one once drained`() {
        val stall = KeyStall()
        stall.output(0, key = false)
        stall.asked()
        // An encoder that repeats the still screen answers within a second.
        assertFalse(stall.due(300, held = true, drained = true))
        assertFalse(stall.due(1_000, held = true, drained = true))
        val stalled = KeyStall.STALL_MS
        assertTrue(stalled > 1_000)
        // Not while video still waits for an ack: the key frame would be held back too.
        assertFalse(stall.due(stalled, held = true, drained = false))
        assertTrue(stall.due(stalled, held = true, drained = true))
        // The new encoder counts afresh, and the next one waits the gap.
        assertFalse(stall.due(stalled + 100, held = true, drained = true))
        assertFalse(stall.due(stalled + KeyStall.GAP_MS - 100, held = true, drained = true))
        assertTrue(stall.due(stalled + KeyStall.GAP_MS, held = true, drained = true))
    }

    @Test
    fun `frames still coming out mean the encoder is fine`() {
        val stall = KeyStall()
        stall.asked()
        for (t in 0L..3_000L step 100) {
            stall.output(t, key = false)
            assertFalse(stall.due(t + 50, held = true, drained = true))
        }
    }

    @Test
    fun `a key frame out ends the wait the computer asked for`() {
        val stall = KeyStall()
        stall.output(0, key = false)
        stall.asked()
        stall.output(100, key = true)
        assertFalse(stall.due(5_000, held = false, drained = true))
    }

    @Test
    fun `frames held back for a slow link count as wanting a key frame`() {
        val stall = KeyStall()
        stall.output(0, key = false)
        assertTrue(stall.due(KeyStall.STALL_MS, held = true, drained = true))
    }

    @Test
    fun `a new encoder clears what was asked of the old one`() {
        val stall = KeyStall()
        stall.output(0, key = false)
        stall.asked()
        stall.restarted(1_000)
        assertFalse(stall.due(2_000, held = false, drained = true))
    }

    @Test
    fun `how long the encoder has given nothing`() {
        val stall = KeyStall()
        assertNull(stall.idleMs(0))
        stall.output(1_000, key = false)
        assertEquals(4_000L, stall.idleMs(5_000))
    }
}
