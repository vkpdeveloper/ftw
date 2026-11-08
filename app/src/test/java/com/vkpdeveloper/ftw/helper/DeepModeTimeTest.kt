package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.helper.DeepModeTime.MINUTE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class DeepModeTimeTest {

    private val start = 1_700_000_000_000L

    @Test
    fun `the countdown rounds up and ends exactly at the end time`() {
        val endsAt = DeepModeTime.endsAt(start, 25)
        assertEquals(start + 25 * MINUTE_MS, endsAt)
        assertEquals(25, DeepModeTime.minutesLeft(endsAt, start))
        assertEquals(25, DeepModeTime.minutesLeft(endsAt, start + 1))
        assertEquals(1, DeepModeTime.minutesLeft(endsAt, endsAt - 1))
        assertEquals(0, DeepModeTime.minutesLeft(endsAt, endsAt))
        assertFalse(DeepModeTime.isDue(endsAt, endsAt - 1))
        assertTrue(DeepModeTime.isDue(endsAt, endsAt))
        // No end time is never due.
        assertFalse(DeepModeTime.isDue(0L, endsAt))
    }

    @Test
    fun `the screen wakes when the shown minute changes`() {
        val endsAt = DeepModeTime.endsAt(start, 25)
        assertEquals(MINUTE_MS, DeepModeTime.millisToNextChange(endsAt, start))
        assertEquals(10_000L, DeepModeTime.millisToNextChange(endsAt, start + 50_000L))
        val now = start + 50_000L
        assertEquals(
            DeepModeTime.minutesLeft(endsAt, now) - 1,
            DeepModeTime.minutesLeft(endsAt, now + DeepModeTime.millisToNextChange(endsAt, now)),
        )
        assertEquals(0L, DeepModeTime.millisToNextChange(endsAt, endsAt + 5))
    }

    @Test
    fun `lengths snap to 25, 50 or 90 and default to 25`() {
        assertEquals(25, DeepModeTime.length(null))
        assertEquals(25, DeepModeTime.length(10))
        assertEquals(50, DeepModeTime.length(45))
        assertEquals(90, DeepModeTime.length(60 * 3))
    }

    @Test
    fun `a session from before lengths ends at 25 minutes, never sooner than 10 from now`() {
        assertEquals(start + 25 * MINUTE_MS, DeepModeTime.legacyEndsAt(start, start + 5 * MINUTE_MS))
        val late = start + 3 * 60 * MINUTE_MS
        assertEquals(late + 10 * MINUTE_MS, DeepModeTime.legacyEndsAt(start, late))
    }

    @Test
    fun `end time reads like the phone's clock`() {
        val utc = TimeZone.getTimeZone("UTC")
        val afternoon = 15 * 60 * MINUTE_MS + 40 * MINUTE_MS
        assertEquals("3:40 pm", DeepModeTime.clock(afternoon, is24Hour = false, zone = utc))
        assertEquals("15:40", DeepModeTime.clock(afternoon, is24Hour = true, zone = utc))
        assertEquals("12:05 am", DeepModeTime.clock(5 * MINUTE_MS, is24Hour = false, zone = utc))
    }
}
