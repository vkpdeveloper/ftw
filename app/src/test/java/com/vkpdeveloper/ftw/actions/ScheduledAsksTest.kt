package com.vkpdeveloper.ftw.actions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class ScheduledAsksTest {
    // 7 Nov 2026 is a Saturday.
    private fun at(month: Int, day: Int, hour: Int, minute: Int = 0) =
        Calendar.getInstance().apply { set(2026, month, day, hour, minute, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun ask(days: Set<Int> = (1..7).toSet(), hour: Int = 20, monthDay: Int = 0) =
        ScheduledAsk("a", "How did my spending go?", days, hour, 0, monthDay = monthDay)

    @Test
    fun runsOnTheNextChosenDayAfterNow() {
        val sundays = ask(days = setOf(7))
        assertEquals(at(Calendar.NOVEMBER, 8, 20), ScheduledAsks.nextRun(sundays, at(Calendar.NOVEMBER, 7, 10)))
        // Exactly at the time means it just ran: next week.
        assertEquals(at(Calendar.NOVEMBER, 15, 20), ScheduledAsks.nextRun(sundays, at(Calendar.NOVEMBER, 8, 20)))
        val weekdays = ask(days = (1..5).toSet(), hour = 8)
        assertEquals(at(Calendar.NOVEMBER, 9, 8), ScheduledAsks.nextRun(weekdays, at(Calendar.NOVEMBER, 7, 7)))
    }

    @Test
    fun monthlyAsksWaitForTheirDate() {
        val first = ask(hour = 9, monthDay = 1)
        assertEquals(at(Calendar.DECEMBER, 1, 9), ScheduledAsks.nextRun(first, at(Calendar.NOVEMBER, 7, 10)))
        assertEquals("1st of every month, 9 am", ScheduledAsks.label(first, is24Hour = false))
        assertEquals("Sundays, 8 pm", ScheduledAsks.label(ask(days = setOf(7)), is24Hour = false))
    }
}
