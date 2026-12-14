package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenHoldTest {
    @Test
    fun `control holds the screen while the computer sends input`() {
        assertTrue(ScreenHold.forControl(wanted = true, controlling = true, paused = false, sinceInputMs = 0))
        assertTrue(ScreenHold.forControl(wanted = true, controlling = true, paused = false, sinceInputMs = ScreenHold.CONTROL_IDLE_MS - 1))
    }

    @Test
    fun `control lets the screen go once the computer is idle`() {
        assertFalse(ScreenHold.forControl(wanted = true, controlling = true, paused = false, sinceInputMs = ScreenHold.CONTROL_IDLE_MS))
        assertFalse(ScreenHold.forControl(wanted = true, controlling = true, paused = false, sinceInputMs = 10 * 60_000L))
    }

    @Test
    fun `control idles out within one to two minutes`() {
        assertTrue(ScreenHold.CONTROL_IDLE_MS in 60_000L..120_000L)
    }

    @Test
    fun `control lets the screen go while the computer's window is out of sight`() {
        assertFalse(ScreenHold.forControl(wanted = true, controlling = true, paused = true, sinceInputMs = 0))
    }

    @Test
    fun `control holds nothing when the computer turned awake off, or nothing is controlled`() {
        assertFalse(ScreenHold.forControl(wanted = false, controlling = true, paused = false, sinceInputMs = 0))
        assertFalse(ScreenHold.forControl(wanted = true, controlling = false, paused = false, sinceInputMs = 0))
    }

    @Test
    fun `agents hold the screen through a request however long it runs`() {
        assertTrue(ScreenHold.forAgents(agents = 1, calls = 1, sinceCallMs = 5 * 60_000L))
    }

    @Test
    fun `agents hold the screen for a while after their last request, then let it go`() {
        assertTrue(ScreenHold.forAgents(agents = 1, calls = 0, sinceCallMs = 0))
        assertTrue(ScreenHold.forAgents(agents = 1, calls = 0, sinceCallMs = ScreenHold.AGENT_MS - 1))
        assertFalse(ScreenHold.forAgents(agents = 1, calls = 0, sinceCallMs = ScreenHold.AGENT_MS))
        assertTrue(ScreenHold.AGENT_MS < LinkAgent.IDLE_MS)
    }

    @Test
    fun `no agents hold nothing`() {
        assertFalse(ScreenHold.forAgents(agents = 0, calls = 1, sinceCallMs = 0))
    }
}
