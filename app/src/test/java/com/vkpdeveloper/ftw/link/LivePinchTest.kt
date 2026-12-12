package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkControl.Px
import com.vkpdeveloper.ftw.link.LivePinch.Two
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
class LivePinchTest {
    /** Android's side, written down: each pair of fingers put down, and each part with both paths, its time and whether it lifted. */
    private class FakeFingers : LivePinch.Fingers {
        data class Part(val a: List<Px>, val b: List<Px>, val ms: Long, val lift: Boolean)

        val downs = mutableListOf<Pair<Px, Px>>()
        val parts = mutableListOf<Part>()
        var refuse = false
        override var broken = false

        override fun down(a: Px, b: Px): Boolean {
            if (refuse) return false
            broken = false
            downs += a to b
            return true
        }

        override fun move(a: List<Px>, b: List<Px>, ms: Long, lift: Boolean): Boolean {
            if (refuse) return false
            parts += Part(a, b, ms, lift)
            return true
        }
    }

    private var clock = 1_000L
    private val fingers = FakeFingers()
    private val pinch = LivePinch(fingers) { clock }

    private fun at(x: Float, y: Float) = Px(x, y)

    @Test
    fun `both fingers go down together and lift together, where they are`() {
        assertTrue(pinch.down(at(100f, 200f), at(300f, 600f)))
        assertEquals(listOf(at(100f, 200f) to at(300f, 600f)), fingers.downs)
        assertTrue(fingers.parts.isEmpty())
        clock += 50
        assertTrue(pinch.move(emptyList(), lift = true))
        val part = fingers.parts.single()
        assertEquals(listOf(at(100f, 200f)), part.a)
        assertEquals(listOf(at(300f, 600f)), part.b)
        assertTrue(part.lift)
        assertFalse(pinch.isDown)
    }

    @Test
    fun `each part moves both fingers from where they are, over the time it took`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        clock += 16
        pinch.move(listOf(Two(at(90f, 180f), at(310f, 620f), 8), Two(at(80f, 160f), at(320f, 640f), 16)), lift = false)
        clock += 16
        pinch.move(listOf(Two(at(70f, 140f), at(330f, 660f), 32)), lift = false)
        val first = fingers.parts[0]
        assertEquals(listOf(at(100f, 200f), at(90f, 180f), at(80f, 160f)), first.a)
        assertEquals(listOf(at(300f, 600f), at(310f, 620f), at(320f, 640f)), first.b)
        assertEquals(16L, first.ms)
        assertFalse(first.lift)
        val second = fingers.parts[1]
        assertEquals(listOf(at(80f, 160f), at(70f, 140f)), second.a)
        assertEquals(listOf(at(320f, 640f), at(330f, 660f)), second.b)
        assertEquals(at(70f, 140f) to at(330f, 660f), pinch.last)
    }

    @Test
    fun `one finger may stay still while the other moves, and both paths stay the same length`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        clock += 16
        pinch.move(listOf(Two(at(100f, 200f), at(320f, 640f), 16)), lift = false)
        val part = fingers.parts.single()
        assertEquals(listOf(at(100f, 200f), at(100f, 200f)), part.a)
        assertEquals(part.a.size, part.b.size)
    }

    @Test
    fun `still fingers send nothing, and a pause before moving does not slow the move`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        clock += 700
        assertTrue(pinch.move(listOf(Two(at(100f, 200f), at(300f, 600f), 700)), lift = false))
        assertTrue(fingers.parts.isEmpty())
        pinch.move(listOf(Two(at(90f, 180f), at(310f, 620f), 900)), lift = false)
        assertEquals(LiveTouch.MAX_SEGMENT_MS, fingers.parts.single().ms)
    }

    @Test
    fun `parts that came in a bunch play faster until the fingers catch up`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        clock += 1
        pinch.move(listOf(Two(at(99f, 198f), at(301f, 602f), 16)), lift = false)
        pinch.move(listOf(Two(at(98f, 196f), at(302f, 604f), 32)), lift = false)
        pinch.move(listOf(Two(at(97f, 194f), at(303f, 606f), 48)), lift = false)
        assertEquals(listOf(16L, 8L, 8L), fingers.parts.map { it.ms })
    }

    @Test
    fun `a pinch Android cut off starts again as new fingers where the computer has them`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        fingers.broken = true
        pinch.move(listOf(Two(at(90f, 180f), at(310f, 620f), 16), Two(at(80f, 160f), at(320f, 640f), 32)), lift = false)
        assertEquals(at(90f, 180f) to at(310f, 620f), fingers.downs.last())
        val part = fingers.parts.single()
        assertEquals(listOf(at(90f, 180f), at(80f, 160f)), part.a)
        assertEquals(listOf(at(310f, 620f), at(320f, 640f)), part.b)
    }

    @Test
    fun `an end after Android cut the pinch off lifts nothing`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        fingers.broken = true
        assertTrue(pinch.move(emptyList(), lift = true))
        assertTrue(fingers.parts.isEmpty())
        assertEquals(1, fingers.downs.size)
        assertFalse(pinch.isDown)
    }

    @Test
    fun `a refused part leaves no finger down`() {
        pinch.down(at(100f, 200f), at(300f, 600f))
        fingers.refuse = true
        assertFalse(pinch.move(listOf(Two(at(90f, 180f), at(310f, 620f), 16)), lift = false))
        assertNull(pinch.last)
        assertFalse(pinch.move(listOf(Two(at(80f, 160f), at(320f, 640f), 32)), lift = false))
    }

    @Test
    fun `a refused press leaves no finger down`() {
        fingers.refuse = true
        assertFalse(pinch.down(at(100f, 200f), at(300f, 600f)))
        assertFalse(pinch.isDown)
        assertFalse(pinch.move(emptyList(), lift = true))
    }

    @Test
    fun `a long burst is thinned, keeping where both fingers end`() {
        pinch.down(at(0f, 0f), at(1000f, 1000f))
        val burst = (1..500).map { Two(at(0f, it.toFloat()), at(1000f, 1000f + it), it.toLong()) }
        pinch.move(burst, lift = false)
        val part = fingers.parts.single()
        assertEquals(LiveTouch.MAX_SEGMENT_POINTS + 1, part.a.size)
        assertEquals(part.a.size, part.b.size)
        assertEquals(at(0f, 500f), part.a.last())
        assertEquals(at(1000f, 1500f), part.b.last())
    }

    @Test
    fun `a pinch path is five numbers a point, and no points is no points`() {
        assertTrue(LinkPinch.parsePairs(JSONArray()).isEmpty())
        assertTrue(LinkPinch.parsePairs(null).isEmpty())
        val one = LinkPinch.parsePairs(JSONArray(listOf(0.1, 0.2, 0.3, 0.4, 16))).single()
        assertEquals(LinkPinch.Spread(0.1f, 0.2f, 0.3f, 0.4f, 16), one)
        // A part cut short by a number is read as far as it is whole.
        assertEquals(1, LinkPinch.parsePairs(JSONArray(listOf(0.1, 0.2, 0.3, 0.4, 16, 0.5, 0.6))).size)
        assertEquals(0L, LinkPinch.parsePairs(JSONArray(listOf(0.1, 0.2, 0.3, 0.4, -5))).single().t)
        assertThrows(LinkError::class.java) { LinkPinch.parsePairs(JSONArray(listOf(0.1, "x", 0.3, 0.4, 16))) }
    }
}
