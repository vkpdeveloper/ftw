package com.vkpdeveloper.ftw.otp

import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeEndTest {
    private val width = 600
    private val height = 130
    private val fling = 1000f

    private fun end(dx: Float, dy: Float, vx: Float = 0f, vy: Float = 0f) = swipeEnd(dx, dy, vx, vy, width, height, fling)

    @Test
    fun `a short slow drag puts the pill back`() {
        assertEquals(Swipe.BACK, end(dx = 120f, dy = 0f))
        assertEquals(Swipe.BACK, end(dx = 0f, dy = -40f))
    }

    @Test
    fun `far enough or flung, it leaves the way it was pushed`() {
        assertEquals(Swipe.RIGHT, end(dx = 260f, dy = 0f))
        assertEquals(Swipe.LEFT, end(dx = -60f, dy = 0f, vx = -2400f))
        assertEquals(Swipe.UP, end(dx = 10f, dy = -80f))
        assertEquals(Swipe.UP, end(dx = 0f, dy = -20f, vy = -2400f))
    }

    @Test
    fun `a fling against the drag does not send it off`() {
        assertEquals(Swipe.BACK, end(dx = 60f, dy = 0f, vx = -2400f))
    }
}
