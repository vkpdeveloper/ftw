package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.helper.DeepModeTime.MINUTE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DeepModeCustomLengthTest {

    private val zone = TimeZone.getTimeZone("Asia/Kolkata")

    private fun at(hour: Int, minute: Int, second: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(2026, Calendar.DECEMBER, 13, hour, minute, second)
        }.timeInMillis

    @Test
    fun `until a later time today ends on that minute`() {
        assertEquals(80, DeepModeTime.minutesUntil(at(15, 40), 17, 0, zone))
        // Part way through a minute rounds up, so the session ends on the minute picked.
        assertEquals(20, DeepModeTime.minutesUntil(at(15, 40, 30), 16, 0, zone))
    }

    @Test
    fun `a time already gone means tomorrow, kept under the longest session`() {
        // 9:00 tomorrow is 17 h 20 min away, more than twelve hours.
        assertEquals(DeepModeTime.MAX_CUSTOM_MINUTES, DeepModeTime.minutesUntil(at(15, 40), 9, 0, zone))
        // Just after midnight is still within the bound.
        assertEquals(9 * 60 + 20, DeepModeTime.minutesUntil(at(15, 40), 1, 0, zone))
    }

    @Test
    fun `a time only a minute or two away still gives the shortest session`() {
        assertEquals(DeepModeTime.MIN_CUSTOM_MINUTES, DeepModeTime.minutesUntil(at(15, 40), 15, 42, zone))
        // The same minute as now is tomorrow, so it is capped, never zero.
        assertEquals(DeepModeTime.MAX_CUSTOM_MINUTES, DeepModeTime.minutesUntil(at(15, 40), 15, 40, zone))
    }

    @Test
    fun `the end time matches the minutes`() {
        val now = at(15, 40)
        val minutes = DeepModeTime.minutesUntil(now, 16, 30, zone)
        assertEquals(at(16, 30), now + minutes * MINUTE_MS)
    }

    @Test
    fun `clock text reads only real times`() {
        assertEquals(9 to 5, DeepModeTime.parseClock("09:05"))
        assertEquals(23 to 59, DeepModeTime.parseClock("23:59"))
        assertNull(DeepModeTime.parseClock("24:00"))
        assertNull(DeepModeTime.parseClock("12:60"))
        assertNull(DeepModeTime.parseClock("noon"))
        assertNull(DeepModeTime.parseClock(""))
    }

    @Test
    fun `the default length is one of the offered lengths`() {
        assertEquals(50, DeepModeTime.defaultLength(50))
        assertEquals(90, DeepModeTime.defaultLength(90))
        assertEquals(DeepModeTime.DEFAULT_MINUTES, DeepModeTime.defaultLength(0))
        assertEquals(DeepModeTime.DEFAULT_MINUTES, DeepModeTime.defaultLength(45))
    }
}
