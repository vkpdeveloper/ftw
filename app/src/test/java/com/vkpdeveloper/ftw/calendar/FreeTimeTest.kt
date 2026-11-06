package com.vkpdeveloper.ftw.calendar

import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.TimeZone

class FreeTimeTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 1_700_006_400_000L // 2023-11-15 00:00 UTC
    private fun at(hour: Int, minute: Int = 0) = day + hour * 3_600_000L + minute * 60_000L

    private fun event(from: Long, to: Long, allDay: Boolean = false, free: Boolean = false) =
        CalendarEvent("x", from, to, allDay, "", "", free)

    @Test
    fun `gaps between merged busy events, inside waking hours`() {
        val events = listOf(
            event(at(9), at(10)),
            event(at(9, 30), at(11)), // overlaps the first
            event(at(13), at(14)),
            event(at(15), at(16), free = true), // marked free: doesn't block
            event(day, day + 86_400_000L, allDay = true), // all-day: doesn't block
        )
        val slots = FreeTime.slots(events, day, day + 86_400_000L, 60 * 60_000L, utc)
        assertEquals(listOf(at(8) to at(9), at(11) to at(13), at(14) to at(21)), slots)
    }

    @Test
    fun `short gaps are skipped and a late start trims the day`() {
        val events = listOf(event(at(12), at(12, 50)), event(at(13, 20), at(18)))
        val slots = FreeTime.slots(events, at(11), at(20), 45 * 60_000L, utc)
        assertEquals(listOf(at(11) to at(12), at(18) to at(20)), slots)
    }

    @Test
    fun `dates and times parse, a bare end date covers the day`() {
        val start = CalendarTools.parse("2026-11-07", endOfDay = false)
        assertEquals(86_400_000L, CalendarTools.parse("2026-11-07", endOfDay = true) - start)
        assertEquals(16 * 3_600_000L, CalendarTools.parse("2026-11-07T16:00", endOfDay = true) - start)
        assertThrows(ToolInputException::class.java) { CalendarTools.parse("next friday", endOfDay = false) }
        assertThrows(ToolInputException::class.java) { CalendarTools.parse("2026-02-30", endOfDay = false) }
    }
}
