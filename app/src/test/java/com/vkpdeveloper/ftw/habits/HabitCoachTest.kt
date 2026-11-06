package com.vkpdeveloper.ftw.habits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitCoachTest {
    // 8 weeks of a daily habit ending Sunday 1 Nov 2026; Fridays mostly missed.
    private val days = (0 until 56).map { HabitDay.addDays("2026-11-01", -it) }

    @Test
    fun `a weekday missed far more than the rest is named`() {
        val owed = days.associateWith { day -> !(HabitDay.isoWeekday(day) == 5 && day != "2026-10-30") }
        assertEquals(listOf("Often missed on Fridays (7 of 8)"), HabitCoach.patterns(owed, emptySet()))
    }

    @Test
    fun `late nights show when misses cluster after them`() {
        val late = days.filterIndexed { i, _ -> i % 7 == 2 }.toSet()
        val owed = days.associateWith { it !in late || it == late.first() }
        val lines = HabitCoach.patterns(owed, late)
        assertTrue(lines.toString(), lines.any { it.startsWith("Missed more after late nights (7 of 8)") })
    }

    @Test
    fun `steady habits and short histories say nothing`() {
        assertTrue(HabitCoach.patterns(days.associateWith { true }, emptySet()).isEmpty())
        assertTrue(HabitCoach.patterns(days.take(5).associateWith { false }, emptySet()).isEmpty())
    }
}
