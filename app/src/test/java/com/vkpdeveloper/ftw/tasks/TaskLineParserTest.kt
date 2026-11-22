package com.vkpdeveloper.ftw.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

/**
 * A misread day silently files a task where the user won't look for it, so
 * every phrase from the design table is pinned here. Today is Thu 5 Nov 2026.
 */
class TaskLineParserTest {

    private val afternoon = at(hour = 14)

    private fun parse(line: String, now: Long = afternoon, dayFirst: Boolean = true) =
        TaskLineParser.parse(line, now, dayFirst)

    private fun assertLands(line: String, text: String, date: String, time: String? = null, now: Long = afternoon) {
        val parsed = parse(line, now)
        assertEquals("text of '$line'", text, parsed.text)
        assertEquals("date of '$line'", date, parsed.date)
        assertEquals("time of '$line'", time, parsed.time)
    }

    @Test
    fun `relative days`() {
        assertLands("Call mom tomorrow 9pm", "Call mom", "2026-11-06", "21:00")
        assertLands("Call mom tmrw", "Call mom", "2026-11-06")
        assertLands("Pay rent today", "Pay rent", "2026-11-05")
        assertLands("Pack day after tomorrow", "Pack", "2026-11-07")
        assertLands("Renew passport in 3 days", "Renew passport", "2026-11-08")
        assertLands("Book flights in 2 weeks", "Book flights", "2026-11-19")
        assertLands("Clean garage this weekend", "Clean garage", "2026-11-07")
        assertLands("Plan sprint next week", "Plan sprint", "2026-11-09")
    }

    @Test
    fun `weekdays are the coming one, never today`() {
        assertLands("Send report friday", "Send report", "2026-11-06")
        assertLands("Send report on fri", "Send report", "2026-11-06")
        assertLands("Standup thursday", "Standup", "2026-11-12")
        assertLands("Dinner next friday", "Dinner", "2026-11-13")
    }

    @Test
    fun `short weekday names need a little word or the end of the line`() {
        assertFalse(parse("Sat down with Aman").hasWhen)
        assertLands("Laundry sat", "Laundry", "2026-11-07")
        assertLands("Laundry on sun", "Laundry", "2026-11-08")
    }

    @Test
    fun `a weekday the task is about stays in the text`() {
        for (line in listOf("Reply to Priya about Saturday", "Ask if Saturday works for Aman", "Notes from last friday", "Call Priya re sunday")) {
            val parsed = parse(line)
            assertFalse(line, parsed.hasWhen)
            assertEquals(line, parsed.text)
        }
        assertLands("Reply to Priya about Saturday on friday", "Reply to Priya about Saturday", "2026-11-06")
    }

    @Test
    fun `a weekday last on the line may carry a time`() {
        assertLands("Standup thursday 9am", "Standup", "2026-11-12", "09:00")
        assertLands("Run saturday morning", "Run", "2026-11-07", "09:00")
    }

    @Test
    fun `calendar dates`() {
        for (line in listOf("Dentist 8 nov", "Dentist nov 8", "Dentist 8th november", "Dentist 8 november 26", "Dentist 8/11")) {
            assertLands(line, "Dentist", "2026-11-08")
        }
        assertLands("Dentist 8th november 10:30", "Dentist", "2026-11-08", "10:30")
        assertLands("Dentist on 8 nov at 4pm", "Dentist", "2026-11-08", "16:00")
    }

    @Test
    fun `numeric dates follow the phone's order`() {
        assertEquals("2026-12-08", parse("Dentist 12/8", dayFirst = false).date)
    }

    @Test
    fun `a past date without a year is next year, with one it stays text`() {
        assertEquals("2027-03-01", parse("Taxes 1 mar").date)
        assertFalse(parse("Taxes 1 mar 2025").hasWhen)
    }

    @Test
    fun `a time alone is today when ahead, otherwise tomorrow`() {
        assertLands("Gym 7pm", "Gym", "2026-11-05", "19:00")
        assertLands("Gym 9am", "Gym", "2026-11-06", "09:00")
        assertLands("Lunch at noon", "Lunch", "2026-11-06", "12:00")
        assertLands("Report 21:00", "Report", "2026-11-05", "21:00")
    }

    @Test
    fun `an hour with no am or pm is the next one`() {
        assertLands("Gym at 7", "Gym", "2026-11-05", "19:00")
        assertLands("Gym at 7", "Gym", "2026-11-06", "07:00", now = at(hour = 21))
        assertLands("Call at 9:30", "Call", "2026-11-05", "21:30")
        assertLands("Call tomorrow at 3", "Call", "2026-11-06", "15:00")
    }

    @Test
    fun `parts of the day`() {
        assertLands("Run tomorrow morning", "Run", "2026-11-06", "09:00")
        assertLands("Call dad this evening", "Call dad", "2026-11-05", "18:00")
    }

    @Test
    fun `words that only look like days stay put`() {
        for (line in listOf("Finish today's notes", "Log in to the bank", "Buy 2 apples", "Morning pages", "Meet at 5th avenue")) {
            val parsed = parse(line)
            assertFalse(line, parsed.hasWhen)
            assertEquals(line, parsed.text)
        }
    }

    @Test
    fun `a day on its own is the task, not an empty one`() {
        val parsed = parse("tomorrow")
        assertEquals("tomorrow", parsed.text)
        assertNull(parsed.date)
    }

    @Test
    fun `spans point at the typed words`() {
        val line = "Call mom tomorrow 9pm"
        val parsed = parse(line)
        assertEquals(listOf("tomorrow", "9pm"), parsed.spans.map { line.substring(it) })
    }

    @Test
    fun `relative days count from the task day after midnight`() {
        // 01:00 Fri is still Thursday's task day, so tomorrow is Friday.
        assertLands("Call mom tomorrow", "Call mom", "2026-11-06", now = at(day = 6, hour = 1))
    }

    private fun at(day: Int = 5, hour: Int): Long = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.NOVEMBER, day, hour, 0)
    }.timeInMillis
}
