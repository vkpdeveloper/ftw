package com.vkpdeveloper.ftw.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class UsageResetTest {
    private val utc = TimeZone.getTimeZone("UTC")

    // Thu 6 Nov 2025, 10:00 UTC
    private val now = 1_762_423_200_000L
    private val hour = 3_600_000L

    @Test
    fun `reset later today is just a time`() {
        assertEquals("6:40 PM", resetTimeLabel(now + 8 * hour + 40 * 60_000, now, timeZone = utc, locale = Locale.US))
    }

    @Test
    fun `reset this week names the day`() {
        assertEquals("Mon, 9:00 AM", resetTimeLabel(now + 95 * hour, now, timeZone = utc, locale = Locale.US))
    }

    @Test
    fun `reset further away is a date`() {
        assertEquals("20 Nov", resetTimeLabel(now + 14 * 24 * hour, now, timeZone = utc, locale = Locale.US))
    }

    @Test
    fun `low usage line only shows under fifteen percent`() {
        assertNull(lowUsageLabel(40, null, now))
        assertNull(lowUsageLabel(0, null, now))
        assertEquals("12% left", lowUsageLabel(12, null, now))
    }

    @Test
    fun `the composer says when messages come back`() {
        assertEquals("Back at 6:40 PM", composerBackLabel(now + 8 * hour + 40 * 60_000, now, timeZone = utc, locale = Locale.US))
        assertEquals("Back Mon, 9:00 AM", composerBackLabel(now + 95 * hour, now, timeZone = utc, locale = Locale.US))
    }

    @Test
    fun `limit message without a reset time stays plain`() {
        assertEquals("Out of messages for now", usageLimitMessage(null, now))
    }
}
