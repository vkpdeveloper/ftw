package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBitrateTest {
    private val ceiling = 8_000_000
    private val frameMs = 33L

    /** One frame's bytes at [rate], 30 frames a second. */
    private fun frameBytes(rate: Int) = rate / 8 / 30

    /**
     * Frames every [frameMs] from [from] for [forMs]; [unacked] bytes wait before each.
     * [busy]: frames as big as the rate allows, else a still screen's tiny ones.
     * Returns the time after the last frame, and every time the rate changed.
     */
    private fun LiveBitrate.feed(
        from: Long,
        forMs: Long,
        unacked: Long,
        dropped: Boolean = false,
        busy: Boolean = true,
        cap: Int = ceiling,
        changes: MutableList<Long> = mutableListOf(),
        targets: LiveTargets = LiveTargets.NORMAL,
    ): Long {
        var t = from
        while (t < from + forMs) {
            val size = if (busy) frameBytes(rate(cap)) else 200
            if (frame(t, unacked, if (dropped) 0 else size, dropped, cap, targets)) changes += t
            t += frameMs
        }
        return t
    }

    @Test
    fun `a link that keeps up stays at what the computer asked for`() {
        val adapt = LiveBitrate()
        val changes = mutableListOf<Long>()
        adapt.feed(0, 60_000, unacked = 10_000, changes = changes)
        assertTrue(changes.isEmpty())
        assertEquals(ceiling, adapt.rate(ceiling))
    }

    @Test
    fun `a dropped frame steps down within one window`() {
        val adapt = LiveBitrate()
        adapt.feed(0, 100, unacked = 10_000)
        adapt.feed(100, 500, unacked = 600_000, dropped = true)
        assertEquals(4_800_000, adapt.rate(ceiling))
    }

    @Test
    fun `a queue that stays steps down, then waits before the next step down`() {
        val adapt = LiveBitrate()
        var t = adapt.feed(0, 600, unacked = 200_000)
        assertEquals(6_000_000, adapt.rate(ceiling))
        t = adapt.feed(t, 900, unacked = 200_000)
        assertEquals(6_000_000, adapt.rate(ceiling))
        adapt.feed(t, 700, unacked = 200_000)
        assertEquals(4_500_000, adapt.rate(ceiling))
    }

    @Test
    fun `short peaks from key frames and the ack step are not a queue`() {
        val adapt = LiveBitrate()
        var t = 0L
        val changes = mutableListOf<Long>()
        repeat(2_000) { i ->
            // Mostly empty, with a key frame's worth waiting now and then.
            val unacked = if (i % 10 == 0) 300_000L else (i % 3) * 12_000L
            if (adapt.frame(t, unacked, frameBytes(ceiling), false, ceiling)) changes += t
            t += frameMs
        }
        assertTrue(changes.isEmpty())
        assertEquals(ceiling, adapt.rate(ceiling))
    }

    @Test
    fun `it never goes under the floor`() {
        val adapt = LiveBitrate()
        adapt.feed(0, 60_000, unacked = 2_000_000, dropped = true)
        assertEquals(LiveBitrate.floor(ceiling), adapt.rate(ceiling))
        assertEquals(1_000_000, adapt.rate(ceiling))
    }

    @Test
    fun `it steps up slowly once the link keeps up, and never past the ceiling`() {
        val adapt = LiveBitrate()
        val downs = mutableListOf<Long>()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true, changes = downs)
        assertEquals(1, downs.size)
        val down = downs.single()
        val ups = mutableListOf<Long>()
        adapt.feed(t, 120_000, unacked = 10_000, changes = ups)
        assertTrue(ups.isNotEmpty())
        assertTrue("held after a step down", ups.first() - down >= LiveBitrate.HOLD_MS)
        ups.zipWithNext().forEach { (a, b) ->
            assertTrue("one step up per ${LiveBitrate.UP_WINDOWS} windows", b - a >= LiveBitrate.UP_WINDOWS * LiveBitrate.WINDOW_MS)
        }
        assertEquals(ceiling, adapt.rate(ceiling))
        assertEquals(1.0, adapt.level, 0.0)
    }

    @Test
    fun `each step up is small`() {
        val adapt = LiveBitrate()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        val before = adapt.rate(ceiling)
        val ups = mutableListOf<Long>()
        var at = t
        while (ups.isEmpty()) at = adapt.feed(at, frameMs, unacked = 10_000, changes = ups)
        val after = adapt.rate(ceiling)
        assertTrue(after > before)
        assertTrue(after <= (before * LiveBitrate.UP).toInt() + 1)
    }

    @Test
    fun `a still screen climbs back slowly, only to under where the trouble began`() {
        val adapt = LiveBitrate()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        assertEquals(4_800_000, adapt.rate(ceiling))
        assertEquals(1.0, adapt.trouble, 0.0)
        val ups = mutableListOf<Long>()
        val after = adapt.feed(t, 15_000, unacked = 1_000, busy = false, changes = ups)
        // 75% of where the trouble began (the ceiling), not past it.
        assertEquals(6_000_000, adapt.rate(ceiling))
        ups.zipWithNext().forEach { (a, b) ->
            assertTrue("one quiet step per ${LiveBitrate.QUIET_UP_WINDOWS} windows", b - a >= LiveBitrate.QUIET_UP_WINDOWS * LiveBitrate.WINDOW_MS)
        }
        // Still there until the trouble is forgotten.
        adapt.feed(after, 4_000, unacked = 1_000, busy = false)
        assertEquals(6_000_000, adapt.rate(ceiling))
    }

    @Test
    fun `once the trouble is forgotten, a still screen climbs back to the ceiling`() {
        val adapt = LiveBitrate()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        adapt.feed(t, 60_000, unacked = 1_000, busy = false)
        assertEquals(ceiling, adapt.rate(ceiling))
    }

    @Test
    fun `a share left at the floor by trouble climbs back while the person only taps`() {
        // The case seen on a real phone: 500 kbit/s for the whole share, a mostly still screen.
        val cap = 4_000_000
        val adapt = LiveBitrate()
        var t = adapt.feed(0, 10_000, unacked = 200_000, dropped = true, cap = cap)
        assertEquals(500_000, adapt.rate(cap))
        t = adapt.feed(t, 20_000, unacked = 5_000, busy = false, cap = cap)
        assertTrue(adapt.rate(cap) > 1_000_000)
        adapt.feed(t, 60_000, unacked = 5_000, busy = false, cap = cap)
        assertEquals(cap, adapt.rate(cap))
    }

    @Test
    fun `trouble that comes back at the same rate keeps the quiet climb down longer`() {
        val adapt = LiveBitrate()
        var t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        t = adapt.feed(t, 60_000, unacked = 1_000, busy = false)
        assertEquals(ceiling, adapt.rate(ceiling))
        assertEquals(LiveBitrate.FORGET_MS, adapt.forgetMs)
        // The same trouble at the ceiling again.
        t = adapt.feed(t, 600, unacked = 600_000, dropped = true)
        assertEquals(2 * LiveBitrate.FORGET_MS, adapt.forgetMs)
        adapt.feed(t, 35_000, unacked = 1_000, busy = false)
        assertEquals(6_000_000, adapt.rate(ceiling))
        // Never kept longer than the most.
        val often = LiveBitrate()
        var at = 0L
        repeat(12) {
            at = often.feed(at, 600, unacked = 600_000, dropped = true)
            at = often.feed(at, 400_000, unacked = 1_000, busy = false)
        }
        assertEquals(LiveBitrate.MAX_FORGET_MS, often.forgetMs)
    }

    @Test
    fun `a busy screen that climbs past the trouble clears it`() {
        val adapt = LiveBitrate()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        adapt.feed(t, 120_000, unacked = 10_000)
        assertEquals(ceiling, adapt.rate(ceiling))
        assertEquals(0.0, adapt.trouble, 0.0)
        assertEquals(LiveBitrate.FORGET_MS, adapt.forgetMs)
    }

    @Test
    fun `a still screen with some queue does not climb`() {
        val adapt = LiveBitrate()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        val held = adapt.rate(ceiling)
        adapt.feed(t, 60_000, unacked = 70_000, busy = false)
        assertEquals(held, adapt.rate(ceiling))
    }

    @Test
    fun `some queue, not much, holds the rate where it is`() {
        val adapt = LiveBitrate()
        val t = adapt.feed(0, 600, unacked = 600_000, dropped = true)
        val held = adapt.rate(ceiling)
        assertEquals(4_800_000, held)
        // Between low (48 KB) and high (90 KB) at 4.8 Mbit/s.
        assertTrue(70_000 > LiveBitrate.low(held) && 70_000 <= LiveBitrate.high(held))
        adapt.feed(t, 60_000, unacked = 70_000)
        assertEquals(held, adapt.rate(ceiling))
    }

    @Test
    fun `a new ceiling keeps the share of it, within the floor`() {
        val adapt = LiveBitrate()
        adapt.feed(0, 600, unacked = 600_000, dropped = true)
        assertEquals(0.6, adapt.level, 1e-9)
        assertEquals(2_400_000, adapt.rate(4_000_000))
        assertEquals(7_200_000, adapt.rate(12_000_000))
        // An eighth of the ceiling, and never under 500 kbit/s or over the ceiling itself.
        assertEquals(500_000, LiveBitrate.floor(2_000_000))
        assertEquals(400_000, LiveBitrate.floor(400_000))
        assertEquals(1_500_000, LiveBitrate.floor(12_000_000))
        assertEquals(400_000, adapt.rate(400_000))
    }

    @Test
    fun `a low ceiling at the floor does not move`() {
        val adapt = LiveBitrate()
        val changes = mutableListOf<Long>()
        adapt.feed(0, 10_000, unacked = 2_000_000, dropped = true, cap = 500_000, changes = changes)
        assertTrue(changes.isEmpty())
        assertEquals(500_000, adapt.rate(500_000))
    }

    @Test
    fun `only a computer that asks for it and acks often`() {
        assertTrue(LiveBitrate.on(setOf(LiveBitrate.FEATURE, LiveVideoGate.FEATURE)))
        assertFalse(LiveBitrate.on(setOf(LiveBitrate.FEATURE)))
        assertFalse(LiveBitrate.on(setOf(LiveVideoGate.FEATURE)))
        assertFalse(LiveBitrate.on(emptySet()))
    }

    @Test
    fun `the queue marks sit between the ack step and what the gate drops at`() {
        for (rate in listOf(500_000, 1_000_000, 4_000_000, 8_000_000, 12_000_000)) {
            assertTrue(LiveBitrate.low(rate) >= LiveVideoGate.LIVE_ACK_EVERY)
            assertTrue(LiveBitrate.high(rate) > LiveBitrate.low(rate))
            assertTrue(LiveBitrate.high(rate) < LiveVideoGate.limit(rate, 0))
        }
    }

    @Test
    fun `while the person controls the phone, a smaller queue steps the rate down`() {
        // 120 KB at 8 Mbit/s: 120 ms, under the usual 150 ms, over the interactive 100 ms.
        val watching = LiveBitrate()
        watching.feed(0, 3_000, unacked = 120_000)
        assertEquals(ceiling, watching.rate(ceiling))
        val controlling = LiveBitrate()
        controlling.feed(0, 600, unacked = 120_000, targets = LiveTargets.INTERACTIVE)
        assertEquals(6_000_000, controlling.rate(ceiling))
    }

    @Test
    fun `interactive targets are tighter, and the usual ones are as before`() {
        assertEquals(LiveTargets.NORMAL, LiveTargets.of(false))
        assertEquals(LiveTargets.INTERACTIVE, LiveTargets.of(true))
        assertEquals(400L, LiveTargets.NORMAL.dropMs)
        assertEquals(LiveBitrate.high(8_000_000), LiveBitrate.high(8_000_000, LiveTargets.NORMAL.highMs))
        assertEquals(150_000L, LiveBitrate.high(8_000_000))
        assertEquals(80_000L, LiveBitrate.low(8_000_000))
        assertEquals(100_000L, LiveBitrate.high(8_000_000, LiveTargets.INTERACTIVE.highMs))
        assertEquals(50_000L, LiveBitrate.low(8_000_000, LiveTargets.INTERACTIVE.lowMs))
        assertTrue(LiveTargets.INTERACTIVE.dropMs in 200L..250L)
        // The ack step's floors still hold at low rates.
        assertEquals(LiveVideoGate.LIVE_ACK_EVERY, LiveBitrate.low(500_000, LiveTargets.INTERACTIVE.lowMs))
    }

    @Test
    fun `a relayed start runs lower and climbs back to the ceiling as the link keeps up`() {
        val adapt = LiveBitrate()
        adapt.startAt(2_000_000, ceiling)
        assertEquals(2_000_000, adapt.rate(ceiling))
        adapt.feed(0, 120_000, unacked = 10_000)
        assertEquals(ceiling, adapt.rate(ceiling))
    }

    @Test
    fun `a start at or over the ceiling, or none, changes nothing`() {
        for (rate in listOf(0, -1, ceiling, ceiling * 2)) {
            val adapt = LiveBitrate()
            adapt.startAt(rate, ceiling)
            assertEquals(ceiling, adapt.rate(ceiling))
        }
    }

    @Test
    fun `a start under the floor starts at the floor`() {
        val adapt = LiveBitrate()
        adapt.startAt(100_000, ceiling)
        assertEquals(LiveBitrate.floor(ceiling), adapt.rate(ceiling))
    }

    @Test
    fun `the start rate needs adaptive bit rate and stays under the ceiling`() {
        assertEquals(2_000_000, LiveBitrate.startRate(ceiling, 2_000_000, adaptive = true))
        assertEquals(ceiling, LiveBitrate.startRate(ceiling, 2_000_000, adaptive = false))
        assertEquals(ceiling, LiveBitrate.startRate(ceiling, 0, adaptive = true))
        assertEquals(ceiling, LiveBitrate.startRate(ceiling, ceiling + 1, adaptive = true))
        assertEquals(LiveBitrate.floor(ceiling), LiveBitrate.startRate(ceiling, 1_000, adaptive = true))
    }
}
