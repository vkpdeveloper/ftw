package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioAwakeTest {
    /** The drain thread's turns every [stepMs] from [from] to [to]; the times a nudge went. */
    private fun RadioAwake.run(from: Long, to: Long, interactive: Boolean, allowed: Boolean = true, stepMs: Long = 20): List<Long> {
        val out = mutableListOf<Long>()
        var t = from
        while (t < to) {
            if (due(t, interactive, allowed)) out += t
            t += stepMs
        }
        return out
    }

    @Test
    fun `while the person controls the phone, something goes out at least every 50 ms`() {
        val radio = RadioAwake()
        val nudges = radio.run(0, 2_000, interactive = true)
        assertTrue(radio.on)
        assertEquals(0L, nudges.first())
        nudges.zipWithNext().forEach { (a, b) ->
            assertTrue(b - a >= RadioAwake.EVERY_MS)
            assertTrue(b - a <= 50)
        }
    }

    @Test
    fun `nothing while only watching, or to a computer that does not list it`() {
        assertTrue(RadioAwake().run(0, 10_000, interactive = false).isEmpty())
        val old = RadioAwake()
        assertTrue(old.run(0, 10_000, interactive = true, allowed = false).isEmpty())
        assertFalse(old.on)
    }

    @Test
    fun `it goes on a moment after the person stops, then ends`() {
        val radio = RadioAwake()
        radio.run(0, 1_000, interactive = true)
        // The last turn that was interactive came at 980 ms.
        val after = radio.run(1_000, 10_000, interactive = false)
        assertTrue(after.isNotEmpty())
        assertTrue(after.last() < 980 + RadioAwake.LINGER_MS)
        assertTrue(after.last() >= 980 + RadioAwake.LINGER_MS - 50)
        assertFalse(radio.on)
    }

    @Test
    fun `the radio is kept awake for under two seconds after the last input`() {
        assertTrue(RadioAwake.LINGER_MS in 1_000L..2_000L)
    }

    @Test
    fun `video going out anyway needs no nudge`() {
        val radio = RadioAwake()
        var nudges = 0
        var t = 0L
        while (t < 2_000) {
            if (radio.due(t, interactive = true, allowed = true)) nudges++
            // A frame every 20 ms.
            radio.sent(t)
            t += 20
        }
        assertEquals(1, nudges)
    }

    @Test
    fun `the nudge is a tiny event of its own type`() {
        val m = RadioAwake.message()
        assertEquals(RadioAwake.TYPE, m.getString("t"))
        assertEquals(1, m.length())
        assertTrue(m.toString().length < 24)
    }
}
