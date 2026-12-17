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
    fun `the reading scan sweeps the screen top to bottom once, and fades in and out`() {
        assertEquals(0f, AgentPointerRules.scanAt(0L), 0f)
        assertEquals(1f, AgentPointerRules.scanAt(AgentPointerRules.SCAN_MS), 1e-4f)
        var last = -1f
        for (t in 0L..AgentPointerRules.SCAN_MS step 20L) {
            val y = AgentPointerRules.scanAt(t)
            assertTrue("only ever down", y >= last)
            last = y
        }
        assertEquals(0f, AgentPointerRules.scanAlpha(0L), 0f)
        assertEquals(1f, AgentPointerRules.scanAlpha(AgentPointerRules.SCAN_MS / 2), 0f)
        assertEquals(0f, AgentPointerRules.scanAlpha(AgentPointerRules.SCAN_MS), 0f)
    }

    @Test
    fun `a glide lands on time, overshoots a hair on long hops only, and settles`() {
        val density = 2.75f
        assertEquals("no overshoot on a short hop", 0f, AgentPointerRules.overshoot(30f * density, density), 0f)
        val over = AgentPointerRules.overshoot(1000f, density)
        assertTrue(over > 0f && over <= AgentPointerRules.OVERSHOOT_SHARE)
        assertTrue("at most a few dp past", over * 1000f <= AgentPointerRules.OVERSHOOT_DP * density + 0.01f)
        for (o in listOf(0f, over)) {
            assertEquals(0f, AgentPointerRules.flight(0f, o), 1e-5f)
            assertEquals("ends exactly on the target", 1f, AgentPointerRules.flight(1f, o), 1e-5f)
        }
        var most = 0f
        var last = -1f
        for (k in 0..100) {
            val plain = AgentPointerRules.flight(k / 100f)
            assertTrue("without overshoot it never goes back", plain >= last - 1e-6f)
            last = plain
            most = maxOf(most, AgentPointerRules.flight(k / 100f, over))
        }
        assertTrue("goes just past", most > 1f && most <= 1f + over + 1e-4f)
        assertEquals(0f, AgentPointerRules.settleOffset(0L), 0f)
        assertEquals(0f, AgentPointerRules.settleOffset(AgentPointerRules.SETTLE_MS), 0f)
        assertTrue(abs(AgentPointerRules.settleOffset(AgentPointerRules.SETTLE_MS / 4)) in 0.01f..4f)
    }

    @Test
    fun `going back the way a drag came is a lift, going on is not`() {
        val d = 2.75f
        // A drag up the screen from (500, 1500) to (500, 500).
        assertTrue(AgentPointerRules.isReturn(500f, 1500f, 500f, 500f, 500f, 1400f, d))
        assertFalse(AgentPointerRules.isReturn(500f, 1500f, 500f, 500f, 500f, 200f, d))
        assertFalse(AgentPointerRules.isReturn(500f, 1500f, 500f, 500f, 900f, 500f, d))
        assertFalse("a tiny drag has nothing to go back on", AgentPointerRules.isReturn(500f, 500f, 500f, 520f, 500f, 500f, d))
    }

    @Test
    fun `the reticle closes on the target within its beat`() {
        assertEquals(AgentPointerRules.RETICLE_FROM_DP, AgentPointerRules.reticleGap(0L), 0f)
        assertEquals(0f, AgentPointerRules.reticleGap(AgentPointerRules.RETICLE_MS), 1e-5f)
        assertTrue(AgentPointerRules.reticleGap(AgentPointerRules.RETICLE_MS / 2) < AgentPointerRules.RETICLE_FROM_DP)
        // It closes while the pointer flies: a glide is longer than the reticle's beat, so aiming adds no time.
        assertTrue(AgentPointerRules.RETICLE_MS < AgentPointerRules.GLIDE_MIN_MS)
    }

    @Test
    fun `typing parks at the field's start with a blinking caret`() {
        assertEquals(155f to 250f, AgentPointerRules.typingSpot(100f, 200f, 900f, 300f, 2.75f))
        val narrow = AgentPointerRules.typingSpot(100f, 200f, 140f, 300f, 2.75f)
        assertTrue("inside a narrow field", narrow.first in 100f..140f)
        assertTrue(AgentPointerRules.caretOn(0L))
        assertFalse(AgentPointerRules.caretOn(AgentPointerRules.CARET_BLINK_MS))
        assertTrue(AgentPointerRules.caretOn(2 * AgentPointerRules.CARET_BLINK_MS))
    }

    @Test
    fun `the done check pops past full size and fades, and waiting breathes`() {
        assertEquals(0f, AgentPointerRules.popScale(0L), 0f)
        assertEquals(1f, AgentPointerRules.popScale(260L), 0f)
        assertTrue((0L..260L step 10L).maxOf { AgentPointerRules.popScale(it) } > 1.1f)
        assertEquals(1f, AgentPointerRules.popAlpha(100L), 0f)
        assertEquals(0f, AgentPointerRules.popAlpha(AgentPointerRules.POP_MS), 0f)
        assertEquals(0f, AgentPointerRules.breath(0L), 1e-5f)
        assertEquals(1f, AgentPointerRules.breath(AgentPointerRules.BREATH_MS / 2), 1e-5f)
        assertEquals(0f, AgentPointerRules.breath(AgentPointerRules.BREATH_MS), 1e-5f)
    }

    @Test
    fun `carried text shows as one short line`() {
        assertEquals("hello world", AgentPointerRules.chipText("  hello\n   world "))
        val long = AgentPointerRules.chipText("a confirmation code that goes on and on")
        assertEquals(AgentPointerRules.CHIP_CHARS, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun `two agents never share a colour`() {
        fun far(a: Int, b: Int): Boolean {
            val dr = ((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)
            val dg = ((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)
            val db = (a and 0xFF) - (b and 0xFF)
            return dr * dr + dg * dg + db * db >= 70 * 70
        }
        val claude = AgentPointerRules.color("claude")
        assertEquals("alone, an agent keeps its own colour", claude, AgentPointerRules.distinct(claude, emptyList()))
        val second = AgentPointerRules.distinct(claude, listOf(claude))
        assertTrue(far(second, claude))
        val third = AgentPointerRules.distinct(claude, listOf(claude, second))
        assertTrue(far(third, claude) && far(third, second))
        // A full turn of the hue wheel is the same colour, within rounding.
        val back = AgentPointerRules.turned(0xFF3B82F6.toInt(), 360f)
        assertFalse(far(back, 0xFF3B82F6.toInt()))
        assertEquals("opaque", 0xFF, (back ushr 24) and 0xFF)
    }

    @Test
    fun `edge arrows, the corner it parks in and the notification hand stay on the screen`() {
        val d = 2.75f
        for (way in listOf("up", "down", "left", "right")) {
            val (x, y) = AgentPointerRules.edgeArrow(way, 0f, 0f, 1080f, 2400f, d)
            assertTrue(way, x in 0f..1080f && y in 0f..2400f)
        }
        assertEquals(90f, AgentPointerRules.edgeArrow("down", 0f, 0f, 1080f, 2400f, d)[2], 0f)
        assertTrue(AgentPointerRules.edgeArrow("down", 0f, 0f, 1080f, 2400f, d)[1] > 2000f)
        val (px, py) = AgentPointerRules.parkSpot(0f, 0f, 1080f, 2400f, d)
        assertTrue("low on the right", px > 900f && px < 1080f && py > 1900f && py < 2400f)
        val (hx, hy) = AgentPointerRules.notificationSpot(0f, 0f, 1080f, d)
        assertEquals(540f, hx, 0f)
        assertTrue(hy in 0f..400f)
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

    @Test
    fun `a drawing of many marks shares out the pen's time, and a small one keeps its pace`() {
        val few = listOf(600L, 400L)
        assertEquals(few, AgentPointerRules.penMs(few))
        val many = listOf(2_500L, 1_600L, 600L, 380L, 300L, 2_000L)
        val shared = AgentPointerRules.penMs(many)
        assertEquals(many.size, shared.size)
        assertTrue("shared ${shared.sum()}", shared.sum() <= AgentPointerRules.DRAW_PEN_BUDGET_MS + many.size * AgentPointerRules.PEN_FLOOR_MS)
        for ((k, ms) in shared.withIndex()) {
            assertTrue("mark $k: $ms", ms in AgentPointerRules.PEN_FLOOR_MS..many[k])
            if (k > 0 && many[k] > many[k - 1]) assertTrue(ms >= shared[k - 1])
        }
        // A mark quicker than the floor keeps its own time; past the longest a mark takes, never more.
        assertEquals(60L, AgentPointerRules.penMs(listOf(60L, 5_000L))[0])
        assertTrue(AgentPointerRules.penMs(listOf(20_000L)).single() <= AgentPointerRules.PEN_MAX_MS)
    }

    @Test
    fun `between the marks of a drawing the pointer moves on quickly`() {
        val density = 3f
        for (px in listOf(100f, 600f, 1_500f, 3_000f)) {
            val ms = AgentPointerRules.drawGlideMs(px, density)
            assertTrue("$px px: $ms", ms < AgentPointerRules.glideMs(px, density, hurry = true))
            assertTrue(ms > 0L)
        }
        assertEquals(0L, AgentPointerRules.drawGlideMs(2f, density))
    }

    /**
     * The 11 marks of the Codex test on the Nord 6 (1272×2772), which took
     * 11.6 s to draw: as the pointer times them now, against before (every
     * glide and every mark at its own pace), the pointer starting mid screen.
     */
    @Test
    fun `the eleven marks that took 11 and a half seconds now draw in under 4`() {
        val w = 1272
        val h = 2772
        val density = 3f
        val marks = AgentMarks.parse(
            org.json.JSONArray(
                """[
                {"kind":"text","text":"Pointer and drawing demonstrations","x":60,"y":180,"color":"blue","size":20},
                {"kind":"arrow","x1":100,"y1":500,"x2":500,"y2":500,"color":"red","width":5},
                {"kind":"circle","x":750,"y":500,"r":100,"color":"green","width":5},
                {"kind":"box","x":90,"y":750,"w":280,"h":160,"color":"blue","width":5},
                {"kind":"highlight","x":480,"y":750,"w":350,"h":120,"color":"yellow"},
                {"kind":"line","x1":100,"y1":1100,"x2":500,"y2":1300,"color":"purple","width":5},
                {"kind":"path","points":[[600,1100],[750,1200],[650,1300],[850,1400]],"color":"red","width":5},
                {"kind":"badge","text":"1","x":150,"y":1600,"color":"blue","size":50},
                {"kind":"tick","x":400,"y":1600,"color":"green","size":60},
                {"kind":"cross","x":650,"y":1600,"color":"red","size":60},
                {"kind":"text","text":"Arrow, circle, box, highlight, line, path, badge, tick and cross","x":60,"y":1950,"color":"blue","size":18}
                ]""",
            ),
            w,
            h,
            density,
        ) { text, size -> text.length * size * 0.5f }
        assertEquals(11, marks.size)
        // How far the pointer goes to each mark's start, from the last one's end.
        var x = w / 2f
        var y = h / 2f
        val hops = marks.map { m ->
            val d = hypot(m.pen[0] - x, m.pen[1] - y)
            x = m.pen[m.pen.size - 2]
            y = m.pen[m.pen.size - 1]
            d
        }
        val before = marks.indices.sumOf { k -> AgentPointerRules.glideMs(hops[k], density) + marks[k].drawMs }
        val pens = AgentPointerRules.penMs(marks.map { it.drawMs })
        val now = marks.indices.sumOf { k ->
            val glide = if (k < marks.lastIndex) AgentPointerRules.drawGlideMs(hops[k], density) else AgentPointerRules.glideMs(hops[k], density)
            glide + pens[k]
        }
        assertTrue("before: $before ms", before in 9_000L..14_000L)
        assertTrue("now: $now ms, before $before ms", now < 4_000L)
        assertTrue("now: $now ms, before $before ms", now * 5 < before * 2)
        assertTrue(AgentPointerRules.drawCapMs(pens) >= now)
    }
}

