package com.vkpdeveloper.ftw.pausedapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedAppGateTest {
    private val wait = 10 * 60_000L

    @Test
    fun `no request means locked`() {
        assertEquals(PausedAppGate.State.Locked, PausedAppGate.state(null, wait, now = 5_000L))
    }

    @Test
    fun `waiting until the pause has elapsed`() {
        val requestedAt = 1_000L
        val state = PausedAppGate.state(requestedAt, wait, now = requestedAt + wait - 1)
        assertTrue(state is PausedAppGate.State.Waiting)
        assertEquals(1L, (state as PausedAppGate.State.Waiting).remainingMillis)
        assertFalse(PausedAppGate.isUnlocked(requestedAt, wait, requestedAt + wait - 1))
    }

    @Test
    fun `unlocked for a window after the pause, then locked again`() {
        val requestedAt = 1_000L
        val opensAt = requestedAt + wait
        assertTrue(PausedAppGate.isUnlocked(requestedAt, wait, opensAt))
        assertTrue(PausedAppGate.isUnlocked(requestedAt, wait, opensAt + PausedAppGate.UNLOCK_WINDOW_MILLIS - 1))
        assertEquals(
            PausedAppGate.State.Locked,
            PausedAppGate.state(requestedAt, wait, opensAt + PausedAppGate.UNLOCK_WINDOW_MILLIS),
        )
    }

    @Test
    fun `wait minutes are clamped`() {
        assertEquals(60_000L, PausedAppGate.waitMillis(0))
        assertEquals(60 * 60_000L, PausedAppGate.waitMillis(999))
    }
}
