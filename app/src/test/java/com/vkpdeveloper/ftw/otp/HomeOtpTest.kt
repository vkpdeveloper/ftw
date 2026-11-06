package com.vkpdeveloper.ftw.otp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOtpTest {
    private val arrived = 1_700_000_000_000L
    private val home = HomeOtp(Otp("482913", "HDFC"), arrived)
    private val minute = 60_000L

    @Test
    fun `shows for ten minutes after the SMS arrives`() {
        assertTrue(home.isLive(arrived))
        assertTrue(home.isLive(arrived + 9 * minute + 59_999))
        assertFalse(home.isLive(arrived + 10 * minute))
        assertFalse(home.isLive(arrived + 60 * minute))
    }

    @Test
    fun `a clock set back before the arrival hides it`() {
        assertFalse(home.isLive(arrived - 1))
    }
}
