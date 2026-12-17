package com.vkpdeveloper.ftw.link

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.hypot

/** What `agent.draw` marks become: checked, placed by an element or the screen, kept on it, and timed. */
class AgentMarksTest {
    private val w = 1080
    private val h = 2400
    private val dp = 3f

    /** Words about half as wide as they are tall per letter, as a plain sans serif. */
    private val measure = { text: String, size: Float -> text.length * size * 0.5f }

    private fun parse(json: String, screenW: Int = w, screenH: Int = h): List<AgentMark> =
        AgentMarks.parse(JSONArray(json), screenW, screenH, dp, measure)

    private fun one(json: String, screenW: Int = w, screenH: Int = h): AgentMark = parse("[$json]", screenW, screenH).single()

    private fun refused(json: String): String {
        try {
            parse(json)
        } catch (e: LinkError) {
            assertEquals("failed", e.code)
            return e.message.orEmpty()
        }
        fail("expected $json to be refused")
        error("unreachable")
    }

    private fun xs(m: AgentMark) = m.pen.filterIndexed { k, _ -> k % 2 == 0 }
    private fun ys(m: AgentMark) = m.pen.filterIndexed { k, _ -> k % 2 == 1 }
    private fun words(m: AgentMark) = m.ink as AgentMark.Ink.Words

    // ---- what a mark needs ---------------------------------------------------

    @Test
    fun `a mark missing what places it is refused by number and kind`() {
        assertEquals(
            "Mark 2 (arrow) needs x1, y1, x2, y2 or an element",
            refused("""[{"kind":"line","x1":1,"y1":1,"x2":50,"y2":50},{"kind":"arrow","x1":10}]"""),
        )
        assertEquals("Mark 1 (circle) needs x, y and r, or an element", refused("""[{"kind":"circle","x":5,"y":5}]"""))
        assertEquals("Mark 1 (box) needs x, y, w and h, or an element", refused("""[{"kind":"box"}]"""))
        assertEquals("Mark 1 (text) needs text", refused("""[{"kind":"text","text":"   "}]"""))
        assertTrue(refused("""[{"kind":"path","points":[[1,2]]}]""").startsWith("Mark 1 (path) needs points"))
        assertTrue(refused("""[{"kind":"text","text":"hi","x":5}]""").startsWith("Mark 1 (text) needs both x and y"))
    }

    @Test
    fun `unknown kinds, colours and oversize requests are refused with what to use`() {
        assertTrue(refused("""[{"x":1}]""").startsWith("Mark 1 needs a kind: circle, box"))
        assertTrue(refused("""[{"kind":"star"}]""").contains("unknown kind \"star\": use circle"))
        assertTrue(refused("""[{"kind":"line","x1":0,"y1":0,"x2":9,"y2":9,"color":"teal"}]""").contains("or #RRGGBB"))
        assertTrue(refused("""[{"kind":"text","text":"${"a".repeat(201)}"}]""").contains("more than 200 characters"))
        assertTrue(refused("""[{"kind":"text","text":"hi","id":"${"x".repeat(41)}"}]""").contains("id longer than 40"))
        val many = (1..13).joinToString(",", "[", "]") { """{"kind":"text","text":"$it"}""" }
        assertEquals("At most 12 marks go in one request", refused(many))
        assertEquals("Mark 1 isn't a mark: send an object with a kind", refused("""[3]"""))
    }

    @Test
    fun `a mark wholly off the screen is refused, one partly on is kept on it`() {
        assertTrue(refused("""[{"kind":"circle","x":-100,"y":500,"r":40}]""").startsWith("Mark 1 (circle) is off the screen"))
        assertTrue(refused("""[{"kind":"line","x1":0,"y1":2500,"x2":500,"y2":2600}]""").contains("off the screen, which is 1080×2400"))
        assertTrue(refused("""[{"kind":"text","text":"hi","x":540,"y":-500}]""").contains("off the screen"))

        val line = one("""{"kind":"line","x1":-50,"y1":100,"x2":500,"y2":100,"width":4}""")
        // The whole stroke, rim included, stays on the screen.
        val inset = 4 * dp / 2 + 1.25f * dp
        assertEquals(inset, line.pen[0], 0.01f)
        assertTrue(xs(line).all { it in 0f..w.toFloat() } && ys(line).all { it in 0f..h.toFloat() })
    }

    // ---- around an element ---------------------------------------------------

    @Test
    fun `a box goes round the element with padding and rounded corners`() {
        val box = one("""{"kind":"box","l":200,"t":600,"r":800,"b":750,"width":4}""")
        val pad = AgentMarks.BOX_PAD_DP * dp + 4 * dp / 2
        assertEquals(200 - pad, xs(box).min(), 0.01f)
        assertEquals(800 + pad, xs(box).max(), 0.01f)
        assertEquals(600 - pad, ys(box).min(), 0.01f)
        assertEquals(750 + pad, ys(box).max(), 0.01f)
        // Drawn all the way round, back to where it began.
        assertEquals(box.pen[0], box.pen[box.pen.size - 2], 0.01f)
        assertEquals(box.pen[1], box.pen[box.pen.size - 1], 0.01f)
        // Rounded: no point sits on the padded box's corner.
        assertTrue((box.pen.indices step 2).none { box.pen[it] == 200 - pad && box.pen[it + 1] == 600 - pad })
    }

    @Test
    fun `a circle round an element takes it all in and ends past where it began`() {
        val l = 100f
        val t = 1000f
        val r = 700f
        val b = 1120f
        val circle = one("""{"kind":"circle","l":$l,"t":$t,"r":$r,"b":$b}""")
        val cx = (l + r) / 2
        val cy = (t + b) / 2
        val rx = (xs(circle).max() - xs(circle).min()) / 2
        val ry = (ys(circle).max() - ys(circle).min()) / 2
        for ((x, y) in listOf(l to t, r to t, l to b, r to b)) {
            val inside = ((x - cx) / rx).let { it * it } + ((y - cy) / ry).let { it * it }
            assertTrue("corner ($x, $y) inside the loop", inside < 1f)
        }
        // A wide row gets a flatter loop, but not as flat as the row.
        assertTrue(rx > ry && rx / ry < (r - l) / (b - t))
    }

    @Test
    fun `a marker loop runs on a little past its start, just outside it`() {
        val loop = AgentMarks.loop(0f, 0f, 100f, 50f)
        val n = loop.size / 2
        fun reach(k: Int) = (loop[2 * k] / 100f).let { it * it } + (loop[2 * k + 1] / 50f).let { it * it }
        assertTrue(reach(0) < 1f && reach(n - 1) > 1f)
        // It starts left of the top and, going clockwise, ends past that, still near it.
        assertTrue(loop[0] < 0f && loop[1] < 0f)
        assertTrue(loop[2 * n - 2] > loop[0])
        assertTrue(hypot(loop[2 * n - 2] - loop[0], loop[2 * n - 1] - loop[1]) < 50f)
    }

    @Test
    fun `an arrow comes from the side with the most room, its tip just off the element`() {
        val gap = AgentMarks.GAP_DP * dp
        // Near the top: from below, pointing up.
        val up = one("""{"kind":"arrow","l":400,"t":100,"r":680,"b":200}""")
        assertEquals(540f, up.pen[2], 0.01f)
        assertEquals(200 + gap, up.pen[3], 0.01f)
        assertTrue(up.pen[1] > up.pen[3])
        // Near the bottom: from above, pointing down.
        val down = one("""{"kind":"arrow","l":400,"t":2200,"r":680,"b":2300}""")
        assertEquals(2200 - gap, down.pen[3], 0.01f)
        assertTrue(down.pen[1] < down.pen[3])
        // On a wide screen, at the left: from the right.
        val left = one("""{"kind":"arrow","l":20,"t":400,"r":200,"b":600}""", screenW = 2400, screenH = 1080)
        assertEquals(200 + gap, left.pen[2], 0.01f)
        assertEquals(500f, left.pen[3], 0.01f)
        assertTrue(left.pen[0] > left.pen[2])
        // A sensible length, whatever the room.
        val shaft = hypot(up.pen[0] - up.pen[2], up.pen[1] - up.pen[3])
        assertTrue(shaft in 32 * dp..96 * dp)
        // Filling the screen, with no room around it: from inside, up to its middle.
        val whole = one("""{"kind":"arrow","l":0,"t":0,"r":$w,"b":$h}""")
        assertEquals(540f, whole.pen[2], 0.01f)
        assertEquals(1200f, whole.pen[3], 0.01f)
        assertTrue(whole.pen[1] > whole.pen[3])
    }

    @Test
    fun `an arrow draws its shaft, then the head's two strokes out from the tip`() {
        val arrow = one("""{"kind":"arrow","x1":100,"y1":1000,"x2":600,"y2":1000}""")
        assertEquals(10, arrow.pen.size)
        val tipX = arrow.pen[2]
        // Both strokes start at the tip and go back and out, one each side.
        assertEquals(tipX, arrow.pen[6], 0.01f)
        assertTrue(arrow.pen[4] < tipX && arrow.pen[8] < tipX)
        assertTrue((arrow.pen[5] - 1000f) * (arrow.pen[9] - 1000f) < 0f)
    }

    @Test
    fun `a highlight sweeps left to right across the element`() {
        val mark = one("""{"kind":"highlight","l":100,"t":500,"r":900,"b":560}""")
        val band = mark.ink as AgentMark.Ink.Band
        assertEquals(4, mark.pen.size)
        assertTrue(mark.pen[0] < 100f && mark.pen[2] > 900f)
        assertEquals(530f, mark.pen[1], 0.01f)
        assertTrue(band.height >= 60f)
    }

    @Test
    fun `an underline runs just under the element, a strike-through across its middle`() {
        val under = one("""{"kind":"underline","l":100,"t":500,"r":900,"b":560,"width":4}""")
        assertEquals(listOf(100f, 900f), xs(under))
        assertTrue(ys(under).all { it > 560f && it < 560f + 4 * dp })
        val strike = one("""{"kind":"strike","x":100,"y":500,"w":800,"h":60}""")
        assertEquals(listOf(530f, 530f), ys(strike))
        assertTrue(under.ink is AgentMark.Ink.Stroke)
        assertEquals("Mark 1 (strike) needs x, y, w and h, or an element", refused("""[{"kind":"strike","x":5,"y":5}]"""))
    }

    @Test
    fun `a spotlight dims all but the element, and a new one takes the last one's place`() {
        val spot = one("""{"kind":"spotlight","l":200,"t":600,"r":800,"b":750}""")
        val ink = spot.ink as AgentMark.Ink.Spot
        val pad = AgentMarks.SPOT_PAD_DP * dp
        assertEquals(AgentMarks.Box(200 - pad, 600 - pad, 800 + pad, 750 + pad), ink.hole)
        // The dimming reaches past every edge of the screen.
        assertTrue(ink.cover.l < 0f && ink.cover.t < 0f && ink.cover.r > w && ink.cover.b > h)
        assertTrue(spot.dims)
        // Against the screen's edge, the hole stops at it.
        assertEquals(0f, (one("""{"kind":"spotlight","l":0,"t":0,"r":300,"b":100}""").ink as AgentMark.Ink.Spot).hole.l, 0.01f)

        val other = one("""{"kind":"spotlight","x":10,"y":10,"w":100,"h":100}""")
        val circle = one("""{"kind":"circle","x":500,"y":500,"r":40}""")
        assertTrue(other.replaces(spot))
        assertTrue(!circle.replaces(spot) && !spot.replaces(circle))
        assertTrue(one("""{"kind":"circle","x":500,"y":500,"r":40,"id":"a"}""").replaces(one("""{"kind":"box","x":1,"y":1,"w":9,"h":9,"id":"a"}""")))
    }

    @Test
    fun `a badge goes beside an element with its number, kept whole on the screen`() {
        val gap = AgentMarks.GAP_DP * dp
        val badge = one("""{"kind":"badge","text":"2","l":300,"t":800,"r":700,"b":900}""")
        val disc = badge.ink as AgentMark.Ink.Disc
        assertEquals(AgentMarks.BADGE_DP * dp / 2, disc.radius, 0.01f)
        // Left of it, level with its middle, clear of it.
        assertEquals(300f - gap - disc.radius, disc.cx, 0.01f)
        assertEquals(850f, disc.cy, 0.01f)
        // No room on the left: on the right. Filling the width: on its top left corner.
        val right = one("""{"kind":"badge","text":"2","l":20,"t":800,"r":700,"b":900}""").ink as AgentMark.Ink.Disc
        assertEquals(700f + gap + right.radius, right.cx, 0.01f)
        val row = one("""{"kind":"badge","text":"2","l":0,"t":800,"r":$w,"b":900}""").ink as AgentMark.Ink.Disc
        assertEquals(800f, row.cy, 0.01f)
        assertTrue(row.cx - row.radius >= 0f && row.cx < 100f)
        assertEquals("2", disc.label)
        // Put down in one press, not drawn along a pen.
        assertEquals(2, badge.pen.size)
        assertEquals(AgentMarks.BADGE_MS, badge.drawMs)

        val corner = one("""{"kind":"badge","text":"1","l":0,"t":0,"r":300,"b":100}""").ink as AgentMark.Ink.Disc
        assertTrue(corner.cx - corner.radius >= 0f && corner.cy - corner.radius >= 0f)
        // Wider labels make a wider badge.
        val wide = one("""{"kind":"badge","text":"10","x":500,"y":500}""").ink as AgentMark.Ink.Disc
        val widest = one("""{"kind":"badge","text":"100","x":500,"y":500}""").ink as AgentMark.Ink.Disc
        assertTrue(widest.radius > wide.radius)

        assertTrue(refused("""[{"kind":"badge","x":5,"y":5}]""").startsWith("Mark 1 (badge) needs text"))
        assertTrue(refused("""[{"kind":"badge","text":"1234","x":5,"y":5}]""").contains("more than 3 characters"))
        assertTrue(refused("""[{"kind":"badge","text":"1"}]""").contains("needs x and y, or an element"))
        assertTrue(refused("""[{"kind":"badge","text":"1","x":-200,"y":500}]""").contains("off the screen"))
    }

    @Test
    fun `a tick is green and a cross red, big in the middle or small on an element`() {
        val tick = one("""{"kind":"tick"}""")
        val disc = tick.ink as AgentMark.Ink.Disc
        assertEquals(w / 2f, disc.cx, 0.01f)
        assertEquals(h / 2f, disc.cy, 0.01f)
        assertEquals(AgentMarks.BIG_STAMP_DP * dp / 2, disc.radius, 0.01f)
        assertEquals(AgentMarks.COLORS["green"], tick.color)
        // The pen draws the tick inside the stamp, short stroke first.
        assertEquals(6, tick.pen.size)
        assertTrue((tick.pen.indices step 2).all { hypot(tick.pen[it] - disc.cx, tick.pen[it + 1] - disc.cy) < disc.radius })
        assertTrue(tick.drawMs >= AgentMarks.STAMP_MS)

        val cross = one("""{"kind":"cross","l":300,"t":800,"r":700,"b":900,"color":"blue"}""")
        val small = cross.ink as AgentMark.Ink.Disc
        assertEquals(700f, small.cx, 0.01f)
        assertEquals(800f, small.cy, 0.01f)
        assertEquals(AgentMarks.STAMP_DP * dp / 2, small.radius, 0.01f)
        assertEquals(AgentMarks.COLORS["blue"], cross.color)
        assertEquals(AgentMarks.COLORS["red"], one("""{"kind":"cross"}""").color)
        // Two strokes that cross in the middle.
        assertEquals(small.cx, cross.pen[4], 0.01f)
        assertEquals(small.cy, cross.pen[5], 0.01f)
    }

    @Test
    fun `a stamp pops in past full size and settles`() {
        assertEquals(0f, AgentMarks.pop(0f), 0.001f)
        assertTrue((1..40).any { AgentMarks.pop(it / 100f) > 1f })
        assertEquals(1f, AgentMarks.pop(0.6f), 0.001f)
        assertEquals(1f, AgentMarks.pop(1f), 0.001f)
    }

    @Test
    fun `a stamp by the screen's edge stays whole as it pops in`() {
        val peak = (0..1000).maxOf { AgentMarks.pop(it / 1000f) }
        for (mark in listOf("""{"kind":"tick","x":0,"y":500,"size":160}""", """{"kind":"badge","text":"1","x":$w,"y":$h,"size":160}""")) {
            val disc = one(mark).ink as AgentMark.Ink.Disc
            val reach = disc.radius * peak + disc.ring / 2f
            assertTrue(mark, disc.cx - reach >= 0f && disc.cx + reach <= w && disc.cy - reach >= 0f && disc.cy + reach <= h)
        }
    }

    // ---- words -----------------------------------------------------------------

    @Test
    fun `words go just above an element, or below it when there is no room above`() {
        val above = one("""{"kind":"text","text":"Tap here","l":300,"t":1200,"r":780,"b":1300}""")
        val line = words(above).lines.single()
        assertTrue(line.baseline < 1200f)
        assertEquals(540f, line.left + line.width / 2, 0.01f)

        val below = one("""{"kind":"text","text":"Tap here","l":300,"t":30,"r":780,"b":130}""")
        val size = words(below).size
        val top = words(below).lines.single().baseline - 0.95f * size
        assertTrue(top >= 130f)
    }

    @Test
    fun `words are centred on the screen by default, or on x and y`() {
        val middle = one("""{"kind":"text","text":"5 + 5 = 10"}""")
        val line = words(middle).lines.single()
        assertEquals(w / 2f, line.left + line.width / 2, 0.01f)
        val size = words(middle).size
        assertEquals(32 * dp, size, 0.01f)
        val blockMid = line.baseline - 0.95f * size + AgentMarks.blockHeight(1, size) / 2
        assertEquals(h / 2f, blockMid, 0.01f)

        val at = one("""{"kind":"text","text":"Hi","x":300,"y":900}""")
        val l = words(at).lines.single()
        assertEquals(300f, l.left + l.width / 2, 0.01f)
        // The pen writes along the baseline, left to right.
        assertEquals(l.left, at.pen[0], 0.01f)
        assertEquals(l.left + l.width, at.pen[2], 0.01f)
        assertEquals(l.baseline, at.pen[1], 0.01f)
    }

    @Test
    fun `words near an edge are kept on the screen`() {
        val mark = one("""{"kind":"text","text":"Over here","x":1070,"y":2390}""")
        val line = words(mark).lines.single()
        val margin = AgentMarks.TEXT_MARGIN_DP * dp
        assertEquals(w - margin, line.left + line.width, 0.01f)
        assertTrue(line.baseline + 0.25f * words(mark).size <= h - margin + 0.01f)
    }

    @Test
    fun `big words stay on their line, smaller, and long ones wrap`() {
        // 10 letters at 160dp is far wider than the screen: one line, as big as fits.
        val big = one("""{"kind":"text","text":"5 + 5 = 10","size":160}""")
        val line = words(big).lines.single()
        assertEquals(w - 2 * AgentMarks.TEXT_MARGIN_DP * dp, line.width, 0.5f)
        assertTrue(words(big).size > 32 * dp)

        val long = one("""{"kind":"text","text":"${"word ".repeat(30).trim()}"}""")
        val lines = words(long).lines
        assertTrue(lines.size > 1)
        assertEquals(32 * dp, words(long).size, 0.01f)
        assertTrue(lines.all { it.width <= w - 2 * AgentMarks.TEXT_MARGIN_DP * dp })
        // Line by line: each line's pen starts below the one before.
        assertTrue((1 until lines.size).all { lines[it].baseline > lines[it - 1].baseline })
        assertEquals(lines.size * 4, long.pen.size)

        val given = one("""{"kind":"text","text":"5 + 5\n= 10"}""")
        assertEquals(listOf("5 + 5", "= 10"), words(given).lines.map { it.text })
    }

    // ---- timing and colour -----------------------------------------------------

    @Test
    fun `drawing takes longer the longer the pen goes, within bounds`() {
        val dot = one("""{"kind":"line","x1":100,"y1":100,"x2":103,"y2":100}""")
        assertEquals(AgentMarks.MIN_MS, dot.drawMs)
        val short = one("""{"kind":"line","x1":100,"y1":100,"x2":400,"y2":100}""")
        val long = one("""{"kind":"line","x1":100,"y1":100,"x2":1000,"y2":2000}""")
        assertTrue(short.drawMs < long.drawMs)
        val points = (0 until 200).joinToString(",", "[", "]") { "[${if (it % 2 == 0) 20 else 1060},${20 + it * 11}]" }
        val scribble = one("""{"kind":"path","points":$points}""")
        assertEquals(AgentMarks.STROKE_MAX_MS, scribble.drawMs)

        val few = one("""{"kind":"text","text":"5 + 5 = 10"}""")
        val most = one("""{"kind":"text","text":"${"a".repeat(200)}"}""")
        assertTrue(few.drawMs in AgentMarks.MIN_MS..AgentMarks.STROKE_MAX_MS)
        assertEquals(AgentMarks.MAX_MS, most.drawMs)
    }

    @Test
    fun `colours by name or hex, the agent's when none, and an edge that shows`() {
        assertEquals(0xFFEF4444.toInt(), AgentMarks.color("Red"))
        assertEquals(0xFF12AB9F.toInt(), AgentMarks.color("#12ab9F"))
        assertNull(AgentMarks.color("#12ab9"))
        assertNull(AgentMarks.color("12ab9f0"))
        assertNull(AgentMarks.color("teal"))
        assertNull(one("""{"kind":"text","text":"hi","color":null}""").color)
        assertEquals(AgentMarks.COLORS["yellow"], one("""{"kind":"text","text":"hi","color":"yellow"}""").color)
        // Light ink gets a dark edge, so it shows on white.
        assertEquals(0xFF18181B.toInt(), AgentMarks.rim(AgentMarks.COLORS.getValue("white")))
        assertEquals(0xFF18181B.toInt(), AgentMarks.rim(AgentMarks.COLORS.getValue("yellow")))
        assertEquals(0xFFFFFFFF.toInt(), AgentMarks.rim(AgentMarks.COLORS.getValue("blue")))
    }

    @Test
    fun `ids and sizes are read, and out of range sizes kept in range`() {
        val mark = one("""{"kind":"text","text":"hi","id":"answer","size":500}""")
        assertEquals("answer", mark.id)
        assertEquals(AgentMarks.MAX_SIZE_DP * dp, words(mark).size, 0.01f)
        val thick = one("""{"kind":"line","x1":100,"y1":100,"x2":400,"y2":100,"width":99}""")
        assertEquals(AgentMarks.MAX_WIDTH_DP * dp, (thick.ink as AgentMark.Ink.Stroke).width, 0.01f)
    }
}
