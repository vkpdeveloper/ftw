package com.vkpdeveloper.ftw.pausedapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedAppGateTest {
    private val wait = 10 * 60_000L
    private val open = 15 * 60_000L

    @Test
    fun `no request means locked`() {
        assertEquals(PausedAppGate.State.Locked, PausedAppGate.state(null, wait, open, now = 5_000L))
    }

    @Test
    fun `waiting until the pause has elapsed`() {
        val requestedAt = 1_000L
        val state = PausedAppGate.state(requestedAt, wait, open, now = requestedAt + wait - 1)
        assertTrue(state is PausedAppGate.State.Waiting)
        assertEquals(1L, (state as PausedAppGate.State.Waiting).remainingMillis)
        assertFalse(PausedAppGate.isUnlocked(requestedAt, wait, open, requestedAt + wait - 1))
    }

    @Test
    fun `unlocked for a window after the pause, then locked again`() {
        val requestedAt = 1_000L
        val opensAt = requestedAt + wait
        assertTrue(PausedAppGate.isUnlocked(requestedAt, wait, open, opensAt))
        assertTrue(PausedAppGate.isUnlocked(requestedAt, wait, open, opensAt + open - 1))
        assertEquals(
            PausedAppGate.State.Locked,
            PausedAppGate.state(requestedAt, wait, open, opensAt + open),
        )
    }

    @Test
    fun `wait and open minutes are clamped`() {
        assertEquals(60_000L, PausedAppGate.waitMillis(0))
        assertEquals(60 * 60_000L, PausedAppGate.waitMillis(999))
        assertEquals(60_000L, PausedAppGate.openMillis(0))
        assertEquals(240 * 60_000L, PausedAppGate.openMillis(999))
    }

    @Test
    fun `an unpause request holds for a full wait`() {
        val requestedAt = 1_000L
        assertEquals(wait, PausedAppGate.unpauseRemaining(requestedAt, wait, now = requestedAt))
        assertEquals(1L, PausedAppGate.unpauseRemaining(requestedAt, wait, now = requestedAt + wait - 1))
        assertEquals(0L, PausedAppGate.unpauseRemaining(requestedAt, wait, now = requestedAt + wait))
    }

    @Test
    fun `only loosening changes wait, and only while a timer runs`() {
        assertFalse(PausedAppGate.waitChangeIsImmediate(current = 10, requested = 1, timerRunning = true))
        assertTrue(PausedAppGate.waitChangeIsImmediate(current = 10, requested = 30, timerRunning = true))
        assertTrue(PausedAppGate.openChangeIsImmediate(current = 15, requested = 5, timerRunning = true))
        assertFalse(PausedAppGate.openChangeIsImmediate(current = 15, requested = 60, timerRunning = true))
    }

    @Test
    fun `loosening applies at once when nothing is in flight`() {
        assertTrue(PausedAppGate.waitChangeIsImmediate(current = 10, requested = 1, timerRunning = false))
        assertTrue(PausedAppGate.openChangeIsImmediate(current = 15, requested = 60, timerRunning = false))
    }
}
