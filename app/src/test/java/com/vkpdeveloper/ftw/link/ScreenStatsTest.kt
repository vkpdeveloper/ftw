package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenStatsTest {
    @Test
    fun `the first call starts counting and nothing is sent before two seconds`() {
        val stats = ScreenStats()
        stats.frame(dropped = false)
        assertNull(stats.due(1_000, 6_000_000, 0))
        stats.frame(dropped = false)
        assertNull(stats.due(2_999, 6_000_000, 0))
    }

    @Test
    fun `frames and drops since the last message, with the bit rate and what waits for an ack`() {
        val stats = ScreenStats()
        stats.due(0, 6_000_000, 0)
        repeat(118) { stats.frame(dropped = false) }
        repeat(2) { stats.frame(dropped = true) }
        val message = stats.due(2_010, 4_500_000, 48_000)
        assertNotNull(message)
        message!!
        assertEquals("screen.stats", message.getString("t"))
        assertEquals(4_500_000, message.getInt("bitrate"))
        assertEquals(120, message.getInt("frames"))
        assertEquals(2, message.getInt("dropped"))
        assertEquals(2_010L, message.getLong("ms"))
        assertEquals(48_000L, message.getLong("unacked"))
        // Counting starts afresh.
        stats.frame(dropped = true)
        val next = stats.due(4_010, 4_500_000, -5)!!
        assertEquals(1, next.getInt("frames"))
        assertEquals(1, next.getInt("dropped"))
        assertEquals(0L, next.getLong("unacked"))
    }

    @Test
    fun `frames before it was asked, or after it stopped, are not counted`() {
        val stats = ScreenStats()
        repeat(10) { stats.frame(dropped = true) }
        stats.due(0, 1, 0)
        stats.frame(dropped = false)
        stats.reset()
        repeat(10) { stats.frame(dropped = true) }
        assertNull(stats.due(5_000, 1, 0))
        stats.frame(dropped = false)
        val message = stats.due(7_000, 1, 0)!!
        assertEquals(1, message.getInt("frames"))
        assertEquals(0, message.getInt("dropped"))
    }

    @Test
    fun `what keeps the Wi-Fi awake goes with each message when given`() {
        val stats = ScreenStats()
        stats.due(0, 1, 0)
        var asked = 0
        val message = stats.due(2_000, 1, 0) {
            asked++
            ScreenStats.Radio(nudge = true, wifiLock = listOf(LiveWifi.LOW_LATENCY, LiveWifi.HIGH_PERF), inFront = false)
        }!!
        assertEquals(1, asked)
        assertEquals(true, message.getBoolean("nudge"))
        assertEquals(LiveWifi.LOW_LATENCY, message.getJSONArray("wifiLock").getString(0))
        assertEquals(2, message.getJSONArray("wifiLock").length())
        assertEquals(false, message.getBoolean("inFront"))
        // Read only when a message goes.
        assertNull(stats.due(2_500, 1, 0) { error("not read") })
        // Without it, as before.
        assertFalse(stats.due(4_000, 1, 0)!!.has("nudge"))
    }

    @Test
    fun `the phone's network and whether the picture waits go with each message when given`() {
        val stats = ScreenStats()
        stats.due(0, 1, 0)
        val message = stats.due(
            2_000,
            1,
            30_000,
            radio = { ScreenStats.Radio(nudge = false, wifiLock = emptyList(), inFront = true, network = PhoneLan.MOBILE, rssi = -61) },
            video = { ScreenStats.Video(idleMs = 12_000, held = true) },
        )!!
        assertEquals("mobile", message.getString("net"))
        assertEquals(-61, message.getInt("rssi"))
        assertEquals(12_000L, message.getLong("idleMs"))
        assertEquals(true, message.getBoolean("held"))
        // Left out when not known.
        val bare = stats.due(
            4_000,
            1,
            0,
            radio = { ScreenStats.Radio(nudge = false, wifiLock = emptyList(), inFront = true) },
            video = { ScreenStats.Video(idleMs = null, held = false) },
        )!!
        assertFalse(bare.has("net"))
        assertFalse(bare.has("rssi"))
        assertFalse(bare.has("idleMs"))
        assertEquals(false, bare.getBoolean("held"))
    }
}
