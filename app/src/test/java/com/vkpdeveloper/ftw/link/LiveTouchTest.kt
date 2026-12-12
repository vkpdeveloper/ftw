package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkControl.Px
import com.vkpdeveloper.ftw.link.LiveTouch.Timed
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class LiveTouchTest {
    /** Android's side, written down: each finger down, and each part with its time and whether it lifted. */
    private class FakeFinger : LiveTouch.Finger {
        val downs = mutableListOf<Px>()
        val parts = mutableListOf<Triple<List<Px>, Long, Boolean>>()
        var refuse = false
        override var broken = false

        override fun down(at: Px): Boolean {
            if (refuse) return false
            broken = false
            downs += at
            return true
        }

        override fun move(path: List<Px>, ms: Long, lift: Boolean): Boolean {
            if (refuse) return false
            parts += Triple(path, ms, lift)
            return true
        }
    }

    private var clock = 1_000L
    private val finger = FakeFinger()
    private val touch = LiveTouch(finger) { clock }

    private fun at(x: Float, y: Float) = Px(x, y)

    @Test
    fun `the finger goes down with the press and lifts with the release, where it is`() {
        assertTrue(touch.down(at(10f, 20f)))
        assertEquals(listOf(at(10f, 20f)), finger.downs)
        assertTrue(finger.parts.isEmpty())
        clock += 90
        assertTrue(touch.move(emptyList(), lift = true))
        assertEquals(listOf(Triple(listOf(at(10f, 20f)), 1L, true)), finger.parts)
        assertFalse(touch.isDown)
    }

    @Test
    fun `each move starts where the finger is and takes as long as it took on the computer`() {
        touch.down(at(0f, 0f))
        clock += 16
        touch.move(listOf(Timed(at(0f, 5f), 8), Timed(at(0f, 10f), 16)), lift = false)
        clock += 16
        touch.move(listOf(Timed(at(0f, 20f), 32)), lift = false)
        assertEquals(Triple(listOf(at(0f, 0f), at(0f, 5f), at(0f, 10f)), 16L, false), finger.parts[0])
        assertEquals(Triple(listOf(at(0f, 10f), at(0f, 20f)), 16L, false), finger.parts[1])
        assertEquals(at(0f, 20f), touch.last)
    }

    @Test
    fun `a still finger sends nothing, and a pause before moving does not slow the move`() {
        touch.down(at(5f, 5f))
        clock += 700
        assertTrue(touch.move(listOf(Timed(at(5f, 5f), 700)), lift = false))
        assertTrue(finger.parts.isEmpty())
        touch.move(listOf(Timed(at(50f, 5f), 900)), lift = false)
        assertEquals(LiveTouch.MAX_SEGMENT_MS, finger.parts.single().second)
    }

    @Test
    fun `parts that came in a bunch play faster until the finger catches up, never under half`() {
        assertEquals(16L, LiveTouch.segmentMs(16, 0))
        assertEquals(10L, LiveTouch.segmentMs(16, 6))
        assertEquals(8L, LiveTouch.segmentMs(16, 100))
        assertEquals(1L, LiveTouch.segmentMs(0, 0))
        assertEquals(LiveTouch.MAX_SEGMENT_MS, LiveTouch.segmentMs(5_000, 0))
        touch.down(at(0f, 0f))
        clock += 1
        // Three parts at once, each 16 ms on the computer: the second and third play behind the first.
        touch.move(listOf(Timed(at(0f, 1f), 16)), lift = false)
        touch.move(listOf(Timed(at(0f, 2f), 32)), lift = false)
        touch.move(listOf(Timed(at(0f, 3f), 48)), lift = false)
        assertEquals(listOf(16L, 8L, 8L), finger.parts.map { it.second })
    }

    @Test
    fun `a touch Android cut off starts again as a new finger where the pointer is`() {
        touch.down(at(0f, 0f))
        finger.broken = true
        touch.move(listOf(Timed(at(0f, 10f), 16), Timed(at(0f, 20f), 32)), lift = false)
        assertEquals(listOf(at(0f, 0f), at(0f, 10f)), finger.downs)
        val part = finger.parts.single()
        assertEquals(listOf(at(0f, 10f), at(0f, 20f)), part.first)
        assertFalse(part.third)
    }

    @Test
    fun `a release after Android cut the touch off taps nothing`() {
        touch.down(at(0f, 0f))
        finger.broken = true
        assertTrue(touch.move(emptyList(), lift = true))
        assertTrue(finger.parts.isEmpty())
        assertEquals(1, finger.downs.size)
        assertFalse(touch.isDown)
    }

    @Test
    fun `a refused part leaves no finger down`() {
        touch.down(at(0f, 0f))
        finger.refuse = true
        assertFalse(touch.move(listOf(Timed(at(0f, 9f), 16)), lift = false))
        assertNull(touch.last)
        assertFalse(touch.move(listOf(Timed(at(0f, 12f), 32)), lift = false))
    }

    @Test
    fun `a long burst is thinned, keeping where it ends`() {
        touch.down(at(0f, 0f))
        val burst = (1..500).map { Timed(at(0f, it.toFloat()), it.toLong()) }
        touch.move(burst, lift = false)
        val path = finger.parts.single().first
        assertEquals(LiveTouch.MAX_SEGMENT_POINTS + 1, path.size)
        assertEquals(at(0f, 500f), path.last())
    }

    @Test
    fun `a part that only says the finger is still down has no points`() {
        assertTrue(LinkControl.parsePoints(JSONArray()).isEmpty())
        assertTrue(LinkControl.parsePoints(null).isEmpty())
        assertThrows(LinkError::class.java) { LinkControl.parsePath(JSONArray()) }
        assertEquals(60_000L, LinkControl.parsePoints(JSONArray(listOf(0.1, 0.2, 60_000)), maxMs = 3_600_000L).single().t)
    }
}
