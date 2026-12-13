package com.vkpdeveloper.ftw.ui.compose.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class HomeTimeLineTextTest {
    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun `morning line shows time, date and charge`() {
        val line = HomeTimeLineText.build(MORNING, battery = 82, is24Hour = false, locale = Locale.UK, zone = utc)
        assertEquals("9:41 · Tue 13 Dec · 82%", line.text)
        assertEquals("9:41, Tue 13 Dec, battery 82%", line.spoken)
    }

    @Test
    fun `evening follows the phone's clock style`() {
        assertEquals("9:05 · Tue 13 Dec · 5%", HomeTimeLineText.build(EVENING, 5, is24Hour = false, locale = Locale.UK, zone = utc).text)
        assertEquals("21:05 · Tue 13 Dec · 5%", HomeTimeLineText.build(EVENING, 5, is24Hour = true, locale = Locale.UK, zone = utc).text)
    }

    @Test
    fun `no battery reading leaves the charge out`() {
        val line = HomeTimeLineText.build(MORNING, battery = null, is24Hour = true, locale = Locale.UK, zone = utc)
        assertEquals("9:41 · Tue 13 Dec", line.text)
        assertEquals("9:41, Tue 13 Dec", line.spoken)
    }

    @Test
    fun `percent scales and rejects missing values`() {
        assertEquals(82, HomeTimeLineText.percent(82, 100))
        assertEquals(50, HomeTimeLineText.percent(128, 256))
        assertEquals(100, HomeTimeLineText.percent(300, 255))
        assertNull(HomeTimeLineText.percent(-1, 100))
        assertNull(HomeTimeLineText.percent(50, 0))
    }

    private companion object {
        const val MORNING = 1_670_924_460_000L // Tue 13 Dec 2022, 09:41 UTC
        const val EVENING = 1_670_965_500_000L // Tue 13 Dec 2022, 21:05 UTC
    }
}
