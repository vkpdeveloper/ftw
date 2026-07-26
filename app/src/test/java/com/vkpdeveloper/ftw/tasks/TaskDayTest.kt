package com.vkpdeveloper.ftw.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Rollover keys entirely off these date strings, so an off-by-one here silently
 * moves or loses a day's tasks.
 */
class TaskDayTest {

    @Test
    fun `today folds the small hours onto the previous day`() {
        // 02:00 is still "yesterday" for task purposes; 05:00 is not.
        val lateNight = at(2026, Calendar.JULY, 25, hour = 2)
        val morning = at(2026, Calendar.JULY, 25, hour = 5)
        assertEquals("2026-07-24", TaskDay.today(lateNight))
        assertEquals("2026-07-25", TaskDay.today(morning))
    }

    @Test
    fun `the boundary itself belongs to the new day`() {
        val boundary = at(2026, Calendar.JULY, 25, hour = TaskDay.ROLLOVER_HOUR)
        assertEquals("2026-07-25", TaskDay.today(boundary))
    }

    @Test
    fun `addDays crosses month and year ends`() {
        assertEquals("2026-08-01", TaskDay.addDays("2026-07-31", 1))
        assertEquals("2027-01-01", TaskDay.addDays("2026-12-31", 1))
        assertEquals("2026-07-31", TaskDay.addDays("2026-08-01", -1))
    }

    @Test
    fun `daysBetween counts whole days in both directions`() {
        assertEquals(1, TaskDay.daysBetween("2026-07-24", "2026-07-25"))
        assertEquals(0, TaskDay.daysBetween("2026-07-25", "2026-07-25"))
        assertEquals(-1, TaskDay.daysBetween("2026-07-25", "2026-07-24"))
        assertEquals(365, TaskDay.daysBetween("2026-01-01", "2027-01-01"))
    }

    @Test
    fun `dates sort lexically the way they sort chronologically`() {
        // Rollover relies on this: it compares stored file names with `<`.
        assertTrue("2026-07-24" < "2026-07-25")
        assertTrue("2026-09-30" < "2026-10-01")
        assertTrue("2026-12-31" < "2027-01-01")
    }

    @Test
    fun `isValid accepts iso dates only`() {
        assertTrue(TaskDay.isValid("2026-07-25"))
        assertFalse(TaskDay.isValid("2026-7-25"))
        assertFalse(TaskDay.isValid("25-07-2026"))
        assertFalse(TaskDay.isValid("habit"))
        assertFalse(TaskDay.isValid(""))
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance(TimeZone.getDefault()).apply {
            clear()
            set(year, month, day, hour, 0, 0)
        }.timeInMillis
}
