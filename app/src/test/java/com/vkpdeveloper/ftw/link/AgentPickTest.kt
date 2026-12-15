package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentPick.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPickTest {
    /**
     * A wheel from [lo] to [hi] in steps of [step], at [start]: forward goes
     * [forwardUp] or the other way, and it [wraps] or stops at its ends. Plays
     * [AgentPick.Walk] to [want]; the moves made and where it ended.
     */
    private class Wheel(val lo: Int, val hi: Int, var at: Int, val step: Int = 1, val forwardUp: Boolean = true, val wraps: Boolean = true) {
        fun shown(): String = at.toString().padStart(2, '0')

        fun rows(): List<String> = listOf(at - step, at, at + step).mapNotNull { v ->
            when {
                v in lo..hi -> v
                !wraps -> null
                v < lo -> hi - (lo - v - step)
                else -> lo + (v - hi - step)
            }
        }.map { it.toString().padStart(2, '0') }

        /** One step; false when it didn't move (an end of a wheel that doesn't wrap). */
        fun move(forward: Boolean): Boolean {
            val up = forward == forwardUp
            val next = at + if (up) step else -step
            at = when {
                next in lo..hi -> next
                !wraps -> return false
                next > hi -> lo
                else -> hi
            }
            return true
        }
    }

    private fun play(wheel: Wheel, want: String, showRows: Boolean = false): Pair<Move, Int> {
        val walk = AgentPick.Walk(want)
        var moves = 0
        while (true) {
            when (val move = walk.next(wheel.shown(), if (showRows) wheel.rows() else emptyList())) {
                Move.DONE, Move.STUCK -> return move to moves
                else -> {
                    moves++
                    if (!wheel.move(move == Move.FORWARD) && !walk.blocked()) return Move.STUCK to moves
                }
            }
        }
    }

    @Test
    fun `numbers come out of what a picker shows`() {
        assertEquals(5.0, AgentPick.number("05")!!, 0.0)
        assertEquals(5.0, AgentPick.number("5 min")!!, 0.0)
        assertEquals(-3.0, AgentPick.number("-3")!!, 0.0)
        assertEquals(7.5, AgentPick.number("7.5 kg")!!, 0.0)
        assertNull(AgentPick.number("PM"))
        assertEquals(5.0, AgentPick.numberOnly(" 05 ")!!, 0.0)
        assertNull(AgentPick.numberOnly("5 min"))
        assertNull(AgentPick.numberOnly("May"))
    }

    @Test
    fun `a match is the same number or the same words`() {
        assertTrue(AgentPick.matches("05", "5"))
        assertTrue(AgentPick.matches("5 min", "05"))
        assertFalse(AgentPick.matches("15", "5"))
        assertTrue(AgentPick.matches("pm", "PM"))
        assertFalse(AgentPick.matches("AM", "PM"))
        assertFalse(AgentPick.matches(null, "5"))
        assertEquals("5", AgentPick.format(5.0))
        assertEquals("7.5", AgentPick.format(7.5))
    }

    @Test
    fun `the shortest way round a wheel that wraps`() {
        assertEquals(-1, AgentPick.shortest(0.0, 55.0, 0.0, 59.0, 1.0))
        assertEquals(1, AgentPick.shortest(0.0, 5.0, 0.0, 59.0, 1.0))
        assertEquals(1, AgentPick.shortest(55.0, 2.0, 0.0, 59.0, 1.0))
        assertEquals(0, AgentPick.shortest(12.0, 12.0, 1.0, 12.0, 1.0))
    }

    @Test
    fun `a wrap shows in a wheel's rows`() {
        assertEquals(AgentPick.Wrap(0.0, 59.0, 1.0), AgentPick.wrapOf(listOf(59.0, 0.0, 1.0)))
        assertEquals(AgentPick.Wrap(0.0, 59.0, 1.0), AgentPick.wrapOf(listOf(1.0, 0.0, 59.0)))
        assertEquals(AgentPick.Wrap(0.0, 55.0, 5.0), AgentPick.wrapOf(listOf(50.0, 55.0, 0.0)))
        assertNull(AgentPick.wrapOf(listOf(4.0, 5.0, 6.0)))
        assertNull(AgentPick.wrapOf(listOf(59.0, 0.0)))
    }

    @Test
    fun `five minutes on a minutes wheel takes five steps`() {
        val wheel = Wheel(0, 59, at = 0)
        assertEquals(Move.DONE to 5, play(wheel, "5"))
        assertEquals(5, wheel.at)
    }

    @Test
    fun `a wheel whose forward goes down is learned after two steps`() {
        val wheel = Wheel(0, 59, at = 10, forwardUp = false)
        val (move, moves) = play(wheel, "20")
        assertEquals(Move.DONE, move)
        assertEquals(20, wheel.at)
        assertTrue("took $moves", moves <= 14)
    }

    @Test
    fun `a wheel that wraps on its first step still gets there`() {
        val wheel = Wheel(0, 59, at = 0, forwardUp = false)
        val (move, moves) = play(wheel, "5")
        assertEquals(Move.DONE, move)
        assertEquals(5, wheel.at)
        assertTrue("took $moves", moves <= 10)
    }

    @Test
    fun `with a wrap in sight it goes the short way round`() {
        val wheel = Wheel(0, 59, at = 0)
        val (move, moves) = play(wheel, "55", showRows = true)
        assertEquals(Move.DONE, move)
        assertEquals(55, wheel.at)
        assertEquals(5, moves)
        val top = Wheel(0, 59, at = 59)
        assertEquals(Move.DONE to 4, play(top, "3", showRows = true))
    }

    @Test
    fun `an end that doesn't move turns it round`() {
        val wheel = Wheel(1, 12, at = 1, forwardUp = false, wraps = false)
        assertEquals(Move.DONE to 5, play(wheel, "5"))
        assertEquals(5, wheel.at)
    }

    @Test
    fun `a value the wheel can't show stops it`() {
        assertEquals(Move.STUCK, play(Wheel(0, 55, at = 0, step = 5), "7").first)
        assertEquals(Move.STUCK, play(Wheel(0, 59, at = 50, wraps = true), "70", showRows = false).first)
        assertEquals(Move.STUCK, play(Wheel(0, 59, at = 0), "70", showRows = true).first)
        assertEquals(Move.STUCK, play(Wheel(1, 12, at = 5, wraps = false), "13").first)
    }

    @Test
    fun `a wheel of words goes forward, then back`() {
        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun")
        var at = 4
        val walk = AgentPick.Walk("feb")
        var moves = 0
        while (true) {
            when (walk.next(months[at])) {
                Move.DONE -> break
                Move.STUCK -> throw AssertionError("stuck at ${months[at]}")
                Move.FORWARD -> if (at < months.lastIndex) at++
                Move.BACKWARD -> if (at > 0) at--
            }
            if (++moves > 50) throw AssertionError("too many steps")
        }
        assertEquals("Feb", months[at])
        assertEquals(AgentPick.Move.DONE, AgentPick.Walk("PM").next("pm"))
    }

    @Test
    fun `it gives up after the most steps`() {
        val walk = AgentPick.Walk("nowhere")
        var last = Move.FORWARD
        var k = 0
        while (last == Move.FORWARD || last == Move.BACKWARD) {
            last = walk.next("v${k++}")
        }
        assertEquals(Move.STUCK, last)
        assertTrue(walk.steps <= AgentPick.MAX_STEPS)
    }

    @Test
    fun `a drag moves all but one of the rows left, no more than fit`() {
        assertEquals(1, AgentPick.dragRows(1, 5))
        assertEquals(1, AgentPick.dragRows(2, 5))
        assertEquals(2, AgentPick.dragRows(3, 5))
        assertEquals(4, AgentPick.dragRows(10, 5))
        assertEquals(2, AgentPick.dragRows(10, 3))
        assertEquals(AgentPick.MAX_DRAG_ROWS, AgentPick.dragRows(50, 9))
        assertEquals(1, AgentPick.dragRows(10, 0))
    }

    @Test
    fun `once the way is known, a wheel goes several rows a drag and stops on the value`() {
        for ((start, want) in listOf(15 to 5, 5 to 45, 0 to 30)) {
            val wheel = Wheel(0, 59, start, wraps = false)
            val walk = AgentPick.Walk(want.toString())
            var drags = 0
            var move = walk.next(wheel.shown())
            while (move == Move.FORWARD || move == Move.BACKWARD) {
                drags++
                repeat(AgentPick.dragRows(walk.rowsLeft(wheel.shown()), 5)) { if (!wheel.move(move == Move.FORWARD)) walk.blocked() }
                move = walk.next(wheel.shown())
            }
            assertEquals(Move.DONE, move)
            assertEquals(want, wheel.at)
            assertTrue("$start to $want took $drags drags", drags < Math.abs(want - start))
        }
    }

    @Test
    fun `before the way is known, or on the way round an end, a drag is one row`() {
        val walk = AgentPick.Walk("05", 0.0, 59.0)
        walk.next("15")
        assertEquals(1, walk.rowsLeft("15"))
    }
}
