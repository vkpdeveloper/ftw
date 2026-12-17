package com.vkpdeveloper.ftw.link

import android.app.Application
import com.vkpdeveloper.ftw.config.LabsConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.hypot

/** Show pointer's colours and motion, worked out without a screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AgentPointerRulesTest {

    @Test
    fun `a drawing clears by itself unless keeping it is asked for`() {
        assertEquals(AgentPointerRules.CLEAR_AFTER_MS, AgentPointerRules.clearAfterMs(JSONObject()))
        assertEquals(15_000L, AgentPointerRules.CLEAR_AFTER_MS)
        assertEquals(5_000L, AgentPointerRules.clearAfterMs(JSONObject().put("clear_ms", 5_000)))
        assertEquals(0L, AgentPointerRules.clearAfterMs(JSONObject().put("clear_ms", 0)))
        assertEquals(1_000L, AgentPointerRules.clearAfterMs(JSONObject().put("clear_ms", 10)))
        assertEquals(AgentPointerRules.MAX_CLEAR_AFTER_MS, AgentPointerRules.clearAfterMs(JSONObject().put("clear_ms", 86_400_000L)))
    }

    @Test
    fun `each known agent has its own colour, and others get the default`() {
        assertEquals(0xFFD97757.toInt(), AgentPointerRules.color("claude"))
        assertEquals(0xFF3B82F6.toInt(), AgentPointerRules.color("codex"))
        assertEquals(AgentPointerRules.GROK_COLOR, AgentPointerRules.color("cursor"))
        assertEquals(AgentPointerRules.DEFAULT_COLOR, AgentPointerRules.color(null))
        assertEquals(AgentPointerRules.DEFAULT_COLOR, AgentPointerRules.color("something-new"))
        val marks = listOf("claude", "codex", "opencode", "antigravity", "cursor", "copilot", "windsurf", "zed", "cline", "goose", "amp", "kiro", "pi")
        val colors = marks.map { AgentPointerRules.color(it) }
        assertEquals("every mark is told apart", marks.size, colors.toSet().size)
        assertFalse(AgentPointerRules.DEFAULT_COLOR in colors)
    }

    @Test
    fun `agent names map to their colour through their mark`() {
        assertEquals(AgentPointerRules.color("claude"), AgentPointerRules.color(AgentActivityRules.mark(null, "Claude Code")))
        assertEquals(AgentPointerRules.color("codex"), AgentPointerRules.color(AgentActivityRules.mark(null, "ChatGPT")))
        assertEquals(AgentPointerRules.GROK_COLOR, AgentPointerRules.color(AgentActivityRules.mark(null, "Grok Build")))
    }

    @Test
    fun `a light colour is drawn with a dark edge`() {
        assertTrue(AgentPointerRules.isLight(AgentPointerRules.GROK_COLOR))
        assertTrue(AgentPointerRules.isLight(0xFFFACC15.toInt()))
        assertFalse(AgentPointerRules.isLight(AgentPointerRules.DEFAULT_COLOR))
        assertFalse(AgentPointerRules.isLight(AgentPointerRules.color("codex")))
    }

    @Test
    fun `glides are quick, grow with distance, and stay within bounds`() {
        val density = 3f
        assertEquals(0L, AgentPointerRules.glideMs(3f, density))
        var last = 0L
        for (dp in listOf(10, 50, 100, 300, 800, 3000)) {
            val ms = AgentPointerRules.glideMs(dp * density, density)
            assertTrue("$dp dp took $ms", ms in AgentPointerRules.GLIDE_MIN_MS..AgentPointerRules.GLIDE_MAX_MS)
            assertTrue(ms >= last)
            last = ms
        }
        assertEquals(AgentPointerRules.GLIDE_MAX_MS, AgentPointerRules.glideMs(10_000f, density))
        assertTrue(AgentPointerRules.glideMs(900f, density, hurry = true) < AgentPointerRules.glideMs(900f, density))
    }

    @Test
    fun `the easing starts at rest, ends on target, and never goes back`() {
        for (ease in listOf(AgentPointerRules::ease, AgentPointerRules::dragEase)) {
            assertEquals(0f, ease(0f), 1e-4f)
            assertEquals(1f, ease(1f), 1e-4f)
            var last = 0f
            for (i in 1..100) {
                val v = ease(i / 100f)
                assertTrue(v >= last - 1e-4f)
                last = v
            }
        }
        // Soft start, long settle: most of the way there by the middle.
        assertTrue(AgentPointerRules.ease(0.5f) > 0.75f)
        assertTrue(AgentPointerRules.ease(0.1f) < 0.2f)
    }

    @Test
    fun `cubic bezier matches the straight line for linear control points`() {
        for (i in 0..10) {
            val t = i / 10f
            assertEquals(t, AgentPointerRules.cubicBezier(0.25f, 0.25f, 0.75f, 0.75f, t), 1e-3f)
        }
    }

    @Test
    fun `short hops go straight and long ones bow up the screen`() {
        val density = 3f
        val (sx, sy) = AgentPointerRules.arc(100f, 100f, 150f, 100f, density)
        assertEquals(125f, sx, 1e-3f)
        assertEquals(100f, sy, 1e-3f)
        // Left to right and right to left both bow upward.
        val (_, ry) = AgentPointerRules.arc(100f, 1000f, 900f, 1000f, density)
        val (_, ly) = AgentPointerRules.arc(900f, 1000f, 100f, 1000f, density)
        assertTrue(ry < 1000f)
        assertTrue(ly < 1000f)
        // The bend is capped.
        val (fx, fy) = AgentPointerRules.arc(0f, 2000f, 1000f, 0f, density)
        assertTrue(hypot(fx - 500f, fy - 1000f) <= 90f * density + 1e-3f)
    }

    @Test
    fun `the curve runs from start to end`() {
        assertEquals(10f, AgentPointerRules.bezier(10f, 50f, 90f, 0f), 1e-4f)
        assertEquals(90f, AgentPointerRules.bezier(10f, 50f, 90f, 1f), 1e-4f)
    }

    @Test
    fun `a press dips and springs back to full size`() {
        assertEquals(1f, AgentPointerRules.pressScale(0L), 0f)
        assertEquals(1f, AgentPointerRules.pressScale(220L), 0f)
        val dip = (1L..219L).minOf { AgentPointerRules.pressScale(it) }
        assertTrue(dip < 0.85f)
        assertTrue(dip >= 0.8f)
        assertTrue(abs(AgentPointerRules.pressScale(219L) - 1f) < 0.01f)
    }

    @Test
    fun `a failed action's shake swings both ways and dies away`() {
        assertEquals(0f, AgentPointerRules.shakeOffset(0L), 0f)
        assertEquals(0f, AgentPointerRules.shakeOffset(AgentPointerRules.SHAKE_MS), 0f)
        val swings = (1L until AgentPointerRules.SHAKE_MS).map { AgentPointerRules.shakeOffset(it) }
        assertTrue(swings.max() > 3f && swings.min() < -3f)
        assertTrue(swings.all { abs(it) <= 6f })
        // Smaller at the end than at the start.
        val half = swings.size / 2
        assertTrue(swings.drop(half).maxOf { abs(it) } < swings.take(half).maxOf { abs(it) })
    }

    @Test
    fun `a tap's drawn size springs back past full size before settling`() {
        val drawn = (1L..219L).map { AgentPointerRules.drawnScale(AgentPointerRules.pressScale(it), 1f) }
        assertTrue("it dips", drawn.min() < 0.85f)
        assertTrue("it springs back past full size", drawn.max() > 1.01f)
        // Held down, it stays smaller.
        assertTrue(AgentPointerRules.drawnScale(1f, 0.84f) < 1f)
        // Two presses at once: the one that moves it more wins, dip or rebound.
        assertEquals(0.82f, AgentPointerRules.strongerPress(1.02f, 0.82f), 0f)
        assertEquals(1.04f, AgentPointerRules.strongerPress(0.99f, 1.04f), 0f)
    }

    @Test
    fun `a ring grows and fades out`() {
        val (r0, s0) = AgentPointerRules.ring(0f, 4f, 24f)
        val (r1, s1) = AgentPointerRules.ring(1f, 4f, 24f)
        assertEquals(4f, r0, 1e-4f)
        assertEquals(1f, s0, 1e-4f)
        assertEquals(24f, r1, 1e-4f)
        assertEquals(0f, s1, 1e-4f)
    }

    @Test
    fun `system gestures start where the real ones do and go the right way`() {
        val (l, t, r, b, d) = listOf(0f, 0f, 1080f, 2400f, 3f)
        // Back slides in from the edge nearer the pointer, at its height, kept off the corners.
        val left = AgentPointerRules.navPath("back", l, t, r, b, 200f, 1200f, d)
        assertTrue(left[0] < 20f && left[2] > left[0])
        assertEquals(1200f, left[1], 0f)
        val right = AgentPointerRules.navPath("back", l, t, r, b, 900f, 10f, d)
        assertTrue(right[0] > 1060f && right[2] < right[0])
        assertEquals(600f, right[1], 0.5f)
        // Home swipes up from the bottom middle; recents goes further.
        val home = AgentPointerRules.navPath("home", l, t, r, b, 900f, 300f, d)
        val recents = AgentPointerRules.navPath("recents", l, t, r, b, 900f, 300f, d)
        assertEquals(540f, home[0], 0f)
        assertTrue(home[1] > 2350f && home[3] < home[1])
        assertTrue(recents[3] < home[3])
        // The shade pulls down from the top; quick settings further.
        val shade = AgentPointerRules.navPath("notifications", l, t, r, b, 900f, 300f, d)
        val qs = AgentPointerRules.navPath("quick_settings", l, t, r, b, 900f, 300f, d)
        assertTrue(shade[1] < 30f && shade[3] > shade[1])
        assertTrue(qs[3] > shade[3])
        // The shade's action fires as it starts; the others once the finger lets go.
        assertEquals(0L, AgentPointerRules.navLeadMs("notifications"))
        assertTrue(AgentPointerRules.navLeadMs("recents") > AgentPointerRules.navLeadMs("home"))
    }

    @Test
    fun `the reading sweep starts at the pointer and reads lines down the screen`() {
        val total = AgentPointerRules.READ_PARTS.sum()
        assertTrue("a short sweep", total in 500L..700L)
        val p = AgentPointerRules.readPath(900f, 2000f, 0f, 0f, 1080f, 2400f)
        assertEquals("one part between each two points", p.size / 2 - 1, AgentPointerRules.READ_PARTS.size)
        assertEquals(900f, p[0], 0f)
        assertEquals(2000f, p[1], 0f)
        var lastY = -1f
        for (i in 0 until AgentPointerRules.READ_LINES) {
            val (sx, sy, ex, ey) = (0 until 4).map { p[2 + 4 * i + it] }
            assertEquals(sy, ey, 0f)
            assertTrue("left to right, on the screen", sx < ex && sx >= 0f && ex <= 1080f)
            assertTrue("each line below the last", sy > lastY)
            lastY = sy
        }
        // The sweep's clock picks the part under way, and ends on the last one, done.
        assertEquals(0 to 0f, AgentPointerRules.partAt(AgentPointerRules.READ_PARTS, 0L))
        assertEquals(1 to 0.5f, AgentPointerRules.partAt(AgentPointerRules.READ_PARTS, 150L + 65L))
        assertEquals(AgentPointerRules.READ_PARTS.lastIndex to 1f, AgentPointerRules.partAt(AgentPointerRules.READ_PARTS, total + 50L))
    }

    @Test
    fun `waiting for marks grows with them and covers the longest request`() {
        val one = AgentPointerRules.drawCapMs(listOf(600L))
        assertTrue(one >= 600L + AgentPointerRules.GLIDE_MAX_MS)
        assertTrue(AgentPointerRules.drawCapMs(listOf(600L, 600L)) > one)
        // The most marks, each as long as one can be: every glide and every mark fits, under the cap.
        val longest = List(AgentMarks.MAX) { AgentMarks.MAX_MS }
        val cap = AgentPointerRules.drawCapMs(longest)
        assertTrue(cap >= longest.sumOf { it + AgentPointerRules.GLIDE_MAX_MS })
        assertTrue(cap < AgentPointerRules.DRAW_WAIT_MAX_MS)
    }

    @Test
    fun `show pointer is off until turned on, and its setting survives the config file`() {
        assertFalse(LabsConfig().agentPointer)
        assertFalse(LabsConfig.fromJson(JSONObject().put("widgets", true)).agentPointer)
        val on = LabsConfig(widgets = false, agentPointer = true)
        assertEquals(on, LabsConfig.fromJson(on.toJson()))
        assertNotEquals(LabsConfig(), on)
    }
}
