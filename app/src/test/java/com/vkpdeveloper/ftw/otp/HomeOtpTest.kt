package com.vkpdeveloper.ftw.otp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOtpTest {
    private val arrived = 1_700_000_000_000L
    private val shown = arrived + 3_000L
    private val home = HomeOtp(Otp("482913", "HDFC"), arrived, shown)
    private val minute = 60_000L

    @Test
    fun `shows for eight seconds from when it went up`() {
        assertTrue(home.isLive(shown))
        assertTrue(home.isLive(shown + 7_999))
        assertFalse(home.isLive(shown + 8_000))
    }

    @Test
    fun `counts as new for ten minutes after the SMS arrives`() {
        assertTrue(home.isNew(arrived + 9 * minute + 59_999))
        assertFalse(home.isNew(arrived + 10 * minute))
    }

    @Test
    fun `a clock set back before the arrival hides it`() {
        assertFalse(home.isLive(shown - 1))
        assertFalse(home.isNew(arrived - 1))
    }
}
