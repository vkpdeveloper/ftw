package com.vkpdeveloper.ftw.link

import android.app.Application
import com.vkpdeveloper.ftw.link.LinkControl.Plan
import com.vkpdeveloper.ftw.link.LinkControl.Point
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
@Config(application = Application::class)
class LinkControlTest {
    @Test
    fun `a click is a tap where it looks`() {
        val plan = LinkControl.plan(listOf(Point(0.5f, 0.25f, 0), Point(0.5f, 0.25f, 60)), 540, 1200, 1080, 2400)
        assertEquals(Plan.Press(LinkControl.Px(540f, 600f), 60), plan)
    }

    @Test
    fun `a still press held long stays one long press`() {
        val plan = LinkControl.plan(listOf(Point(0.1f, 0.1f, 0), Point(0.101f, 0.1f, 400), Point(0.1f, 0.1f, 900)), 540, 1200, 1080, 2400)
        assertTrue(plan is Plan.Press)
        assertEquals(900L, (plan as Plan.Press).ms)
    }

    @Test
    fun `a quick drag is a swipe with no hold`() {
        val points = listOf(Point(0.5f, 0.8f, 0), Point(0.5f, 0.6f, 40), Point(0.5f, 0.3f, 120))
        val plan = LinkControl.plan(points, 540, 1200, 1080, 2400) as Plan.Drag
        assertEquals(0L, plan.holdMs)
        assertEquals(120L, plan.moveMs)
        assertEquals(LinkControl.Px(540f, 1920f), plan.path.first())
        assertEquals(LinkControl.Px(540f, 720f), plan.path.last())
    }

    @Test
    fun `a press held before moving keeps its hold`() {
        val points = listOf(Point(0.2f, 0.2f, 0), Point(0.2f, 0.2f, 600), Point(0.5f, 0.5f, 900))
        val plan = LinkControl.plan(points, 540, 1200, 1080, 2400) as Plan.Drag
        assertEquals(600L, plan.holdMs)
        assertEquals(300L, plan.moveMs)
    }

    @Test
    fun `a turned phone letterboxed in the mirror maps through the bars`() {
        // A 540x1200 portrait mirror of a 2400x1080 landscape screen: scale 0.225, bars above and below.
        val scale = 540f / 2400f
        val barH = (1200 - 1080 * scale) / 2f
        val centre = LinkControl.toScreen(0.5f, 0.5f, 540, 1200, 2400, 1080, clamp = false)!!
        assertEquals(1200f, centre.x, 0.5f)
        assertEquals(540f, centre.y, 0.5f)
        // A click on the black bar is nowhere on the phone.
        assertNull(LinkControl.toScreen(0.5f, barH / 2f / 1200f, 540, 1200, 2400, 1080, clamp = false))
        assertNull(LinkControl.plan(listOf(Point(0.5f, 0.01f, 0)), 540, 1200, 2400, 1080))
    }

    @Test
    fun `the path arrives flat as x, y, t`() {
        val points = LinkControl.parsePath(JSONArray(listOf(0.1, 0.2, 0, 0.3, 0.4, 50)))
        assertEquals(listOf(Point(0.1f, 0.2f, 0), Point(0.3f, 0.4f, 50)), points)
    }

    @Test
    fun `a point that is not a number is no gesture`() {
        assertThrows(LinkError::class.java) { LinkControl.parsePath(JSONArray(listOf("NaN", 0.2, 0))) }
        assertThrows(LinkError::class.java) { LinkControl.parsePath(JSONArray(listOf(0.1, "Infinity", 0))) }
    }

    @Test
    fun `times past the longest gesture are capped`() {
        val points = LinkControl.parsePath(JSONArray(listOf(0.1, 0.2, Long.MAX_VALUE)))
        assertEquals(10_000L, points.single().t)
    }

    @Test
    fun `the computer cannot open the power menu`() {
        assertFalse("power" in LinkControl.NAV)
    }

    @Test
    fun `a share offers show only first, so it is the default`() {
        val choices = LinkControl.shareChoices("Studio Mac")
        assertEquals(listOf("Show only", "Show and let Studio Mac control"), choices)
    }

    @Test
    fun `the computer name in the ask stays one short line`() {
        assertEquals("Studio Mac Show only", LinkControl.askName("Studio Mac\n\nShow only"))
        assertEquals("your computer", LinkControl.askName(" \n\t"))
        assertEquals(40, LinkControl.askName("x".repeat(80)).length)
    }

    @Test
    fun `control comes only with a share the person picked it for`() {
        assertFalse(LinkControl.grants(available = true, picked = false))
        assertFalse(LinkControl.grants(available = false, picked = true))
        assertFalse(LinkControl.grants(available = false, picked = false))
        assertTrue(LinkControl.grants(available = true, picked = true))
    }
}
