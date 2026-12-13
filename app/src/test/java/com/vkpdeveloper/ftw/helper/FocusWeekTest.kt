package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class FocusWeekTest {

    private val zone = TimeZone.getTimeZone("Asia/Kolkata")

    // Sunday 13 December 2026, 3 pm.
    private val now = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.DECEMBER, 13, 15, 0, 0)
    }.timeInMillis

    private fun session(startedAt: String, minutes: Int) =
        DeepWorkSession(startedAt = startedAt, endedAt = null, totalMinutes = minutes, goal = null, description = null)

    @Test
    fun `the week starts at midnight on the phone's first day`() {
        val monday = Calendar.getInstance(zone).apply {
            clear()
            set(2026, Calendar.DECEMBER, 7, 0, 0, 0)
        }.timeInMillis
        val sunday = Calendar.getInstance(zone).apply {
            clear()
            set(2026, Calendar.DECEMBER, 13, 0, 0, 0)
        }.timeInMillis
        assertEquals(monday, FocusWeek.weekStart(now, zone, Calendar.MONDAY))
        assertEquals(sunday, FocusWeek.weekStart(now, zone, Calendar.SUNDAY))
    }

    @Test
    fun `only this week's sessions count`() {
        val sessions = listOf(
            session("2026-12-06T10:00:00+05:30", 90), // last week
            session("2026-12-07T09:00:00+05:30", 50),
            session("2026-12-10T21:15:00+05:30", 25),
            // Written in another zone, still this week.
            session("2026-12-13T04:00:00Z", 30),
            session("not a time", 40),
        )
        assertEquals(105, FocusWeek.minutesThisWeek(sessions, now, zone, Calendar.MONDAY))
        // A week that starts on Sunday has only today's.
        assertEquals(30, FocusWeek.minutesThisWeek(sessions, now, zone, Calendar.SUNDAY))
    }

    @Test
    fun `durations read in hours and minutes`() {
        assertEquals("45 min", FocusWeek.duration(45))
        assertEquals("2 h", FocusWeek.duration(120))
        assertEquals("3 h 20 min", FocusWeek.duration(200))
        assertEquals("3 h 20 min focused this week", FocusWeek.line(200))
        assertNull(FocusWeek.line(0))
    }
}
