package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentSettle.Companion.CONTENT
import com.vkpdeveloper.ftw.link.AgentSettle.Companion.SCROLL
import com.vkpdeveloper.ftw.link.AgentSettle.Companion.STATE
import com.vkpdeveloper.ftw.link.AgentSettle.Companion.SYSTEM_UI
import com.vkpdeveloper.ftw.link.AgentSettle.Companion.WINDOWS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The traces and expectations of apps/desktop/bench/settle-sim.ts, rule E. */
class AgentSettleTest {
    private class Ev(val t: Long, val pkg: String, val kind: Int, val node: String)

    private class Trace(val events: List<Ev>, val loadingUntil: Long = 0)

    private val app = "com.example"
    private val ime = "com.example.keyboard"
    private val cap = 3_000L

    private fun every(from: Long, to: Long, step: Long, pkg: String, kind: Int, node: String): List<Ev> =
        (from..to step step).map { Ev(it, pkg, kind, node) }

    /** A view that keeps going until past the cap. */
    private fun forever(step: Long, node: String) = every(step, cap + 500, step, app, CONTENT, node)

    /** When the phone would hand the screen back: settled, and no spinner. */
    private fun settledAt(trace: Trace, foreground: String? = app, anyApp: Boolean = false): Long {
        val settle = AgentSettle(0, foreground, setOf(SYSTEM_UI, ime), anyApp)
        val events = trace.events.sortedBy { it.t }
        var next = 0
        for (now in 0..cap) {
            while (next < events.size && events[next].t == now) {
                val e = events[next++]
                settle.feed(e.t, e.kind, e.pkg, e.node.hashCode())
            }
            if (settle.settled(now) && now >= trace.loadingUntil) return now
        }
        return cap
    }

    @Test
    fun `a switch settles 150 ms after it changes`() {
        assertEquals(155L, settledAt(Trace(listOf(Ev(5, app, CONTENT, "switch")))))
    }

    @Test
    fun `a new screen waits out its transition and the spinner until the list lands`() {
        val trace = Trace(
            listOf(Ev(15, app, STATE, "window")) + every(31, 330, 16, app, CONTENT, "transition") +
                listOf(Ev(480, app, CONTENT, "list"), Ev(520, app, CONTENT, "list"), Ev(560, app, CONTENT, "row")),
            loadingUntil = 480,
        )
        assertEquals(710L, settledAt(trace))
    }

    @Test
    fun `keyboard suggestions don't count`() {
        val trace = Trace(listOf(Ev(3, app, CONTENT, "field"), Ev(25, app, CONTENT, "send")) + every(40, 160, 40, ime, CONTENT, "suggest"))
        assertEquals(175L, settledAt(trace))
    }

    @Test
    fun `a smooth scroll counts to its end`() {
        val trace = Trace(every(0, 280, 16, app, SCROLL, "list") + Ev(290, app, CONTENT, "list"))
        assertEquals(440L, settledAt(trace))
    }

    @Test
    fun `a live typing dot stops counting once it is seen to tick`() {
        val trace = Trace(listOf(Ev(10, app, CONTENT, "msg"), Ev(300, app, CONTENT, "tick")) + forever(60, "typing"))
        assertEquals(690L, settledAt(trace))
    }

    @Test
    fun `the status bar alone settles soon after the action`() {
        val trace = Trace(listOf(Ev(120, SYSTEM_UI, CONTENT, "clock"), Ev(700, SYSTEM_UI, CONTENT, "notif")))
        assertEquals(250L, settledAt(trace))
    }

    @Test
    fun `a playing video's seek bar stops counting`() {
        val trace = Trace(listOf(Ev(10, app, CONTENT, "playpause")) + forever(33, "seekbar"))
        assertEquals(678L, settledAt(trace))
    }

    @Test
    fun `a spinner holds it until the server answers`() {
        val trace = Trace(listOf(Ev(20, app, CONTENT, "spinner")) + every(650, 720, 16, app, CONTENT, "list"), loadingUntil = 650)
        assertEquals(864L, settledAt(trace))
    }

    @Test
    fun `a late answer with no sign on screen is missed, as in the model`() {
        assertEquals(250L, settledAt(Trace(every(650, 720, 16, app, CONTENT, "list"))))
    }

    @Test
    fun `shimmer placeholders wait for the content`() {
        val trace = Trace(
            listOf(Ev(10, app, STATE, "window")) + every(20, 900, 50, app, CONTENT, "shimmer") +
                listOf(Ev(900, app, CONTENT, "list"), Ev(940, app, CONTENT, "row")),
            loadingUntil = 900,
        )
        assertEquals(1_090L, settledAt(trace))
    }

    @Test
    fun `a window from another app puts it in front`() {
        val other = "com.android.intentresolver"
        val trace = Trace(listOf(Ev(20, other, STATE, "chooser"), Ev(200, other, CONTENT, "targets"), Ev(340, app, CONTENT, "behind")))
        assertEquals(350L, settledAt(trace))
    }

    @Test
    fun `the status bar's own windows never take the front`() {
        val trace = Trace(listOf(Ev(20, SYSTEM_UI, STATE, "heads-up"), Ev(200, SYSTEM_UI, CONTENT, "heads-up")))
        assertEquals(250L, settledAt(trace))
    }

    @Test
    fun `the shade counts when the action opened it`() {
        val trace = Trace(listOf(Ev(20, SYSTEM_UI, STATE, "shade"), Ev(200, SYSTEM_UI, CONTENT, "tiles")))
        assertEquals(350L, settledAt(trace, anyApp = true))
        assertEquals(250L, settledAt(trace))
    }

    @Test
    fun `with no app known yet, the first one heard from is in front`() {
        assertEquals(160L, settledAt(Trace(listOf(Ev(10, app, CONTENT, "x"))), foreground = null))
    }

    @Test
    fun `window list changes count whoever sends them, and events before the action don't`() {
        val settle = AgentSettle(1_000, app, setOf(SYSTEM_UI))
        settle.feed(900, CONTENT, app, 1)
        assertEquals(1_250L, settle.quietAt())
        settle.feed(1_100, WINDOWS, null, 2)
        assertEquals(1_250L, settle.quietAt())
        settle.feed(1_200, WINDOWS, null, 2)
        assertEquals(1_350L, settle.quietAt())
        assertFalse(settle.settled(1_349))
        assertTrue(settle.settled(1_350))
    }

    @Test
    fun `an irregular beat is a real change, not an animation`() {
        val times = listOf(0L, 40, 140, 230, 330, 380, 520, 560)
        val trace = Trace(times.map { Ev(it, app, CONTENT, "list") })
        assertEquals(710L, settledAt(trace))
    }

    @Test
    fun `two views of one kind ticking at different beats settle like one`() {
        val one = Trace(listOf(Ev(10, app, CONTENT, "msg")) + forever(60, "text"))
        val two = Trace(listOf(Ev(10, app, CONTENT, "msg")) + forever(60, "text") + forever(100, "text"))
        val three = Trace(listOf(Ev(10, app, CONTENT, "msg")) + forever(50, "text") + forever(70, "text") + forever(110, "text"))
        assertEquals(690L, settledAt(one))
        assertEquals(750L, settledAt(two))
        assertTrue(settledAt(three) < 1_000L)
    }

    @Test
    fun `a beat that misses a step, as when Android sends two views' changes from their parent, still ticks`() {
        val text = every(100, cap + 500, 100, app, CONTENT, "text").filter { it.t % 1_000 != 0L }
        val trace = Trace(listOf(Ev(10, app, CONTENT, "msg")) + text + every(1_000, cap, 1_000, app, CONTENT, "parent"))
        assertEquals(650L, settledAt(trace))
    }

    @Test
    fun `real changes among two beats count, and keep the beats counting while they are in view`() {
        val burst = listOf(30L, 70, 160, 210, 300, 340, 450, 520, 610, 700, 780, 850, 960, 1_010, 1_100).map { Ev(it, app, CONTENT, "text") }
        assertEquals(2_050L, settledAt(Trace(forever(60, "text") + forever(100, "text") + burst)))
        assertEquals(1_250L, settledAt(Trace(burst)))
    }

    @Test
    fun `every change of a dense irregular stream, as when a list loads, counts`() {
        var seed = 7L
        var t = 0L
        val times = List(60) {
            seed = (seed * 1_103_515_245 + 12_345) % 2_147_483_648
            t += 10 + seed % 90
            t
        }
        val settle = AgentSettle(0, app, emptySet())
        for (at in times) {
            settle.feed(at, CONTENT, app, 1)
            assertEquals(at + AgentSettle.QUIET_MS, settle.quietAt())
        }
    }

    @Test
    fun `the event ring hands each event on once, and only the newest when it overflowed`() {
        val ring = AgentSettle.Events(4)
        val seen = mutableListOf<Long>()
        var at = ring.drain(0) { t, _, _, _ -> seen += t }
        assertEquals(0L, at)
        for (t in 1L..3L) ring.add(t, CONTENT, app, 0)
        at = ring.drain(at) { t, _, _, _ -> seen += t }
        assertEquals(listOf(1L, 2L, 3L), seen)
        for (t in 4L..9L) ring.add(t, STATE, app, 0)
        seen.clear()
        at = ring.drain(at) { t, kind, pkg, _ ->
            assertEquals(STATE, kind)
            assertEquals(app, pkg)
            seen += t
        }
        assertEquals(listOf(6L, 7L, 8L, 9L), seen)
        assertEquals(9L, at)
        seen.clear()
        ring.drain(at) { t, _, _, _ -> seen += t }
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `a display's settle sees its own events and those with no display, not another test display's`() {
        val ring = AgentSettle.Events(8)
        ring.add(1L, CONTENT, app, 0, display = 0)
        ring.add(2L, CONTENT, app, 0, display = 4)
        ring.add(3L, CONTENT, app, 0, display = 5)
        ring.add(4L, WINDOWS, null, 0, display = -1)
        val seen = mutableListOf<Long>()
        ring.drain(0, display = 4) { t, _, _, _ -> seen += t }
        assertEquals(listOf(2L, 4L), seen)
        seen.clear()
        ring.drain(0) { t, _, _, _ -> seen += t }
        assertEquals(listOf(1L, 2L, 3L, 4L), seen)
    }

    @Test
    fun `spinners are indeterminate progress bars`() {
        assertTrue(AgentSettle.isSpinner("android.widget.ProgressBar", hasRange = false))
        assertTrue(AgentSettle.isSpinner("com.google.android.material.progressindicator.CircularProgressIndicator", hasRange = false))
        assertFalse(AgentSettle.isSpinner("android.widget.ProgressBar", hasRange = true))
        assertFalse(AgentSettle.isSpinner("android.widget.SeekBar", hasRange = false))
        assertFalse(AgentSettle.isSpinner(null, hasRange = false))
    }

    @Test
    fun `an event's view is told apart by window, class and change`() {
        val a = AgentSettle.key(3, "android.widget.TextView", 2)
        assertEquals(a, AgentSettle.key(3, "android.widget.TextView", 2))
        assertTrue(a != AgentSettle.key(4, "android.widget.TextView", 2))
        assertTrue(a != AgentSettle.key(3, "android.widget.SeekBar", 2))
        assertTrue(a != AgentSettle.key(3, "android.widget.TextView", 1))
    }
}
