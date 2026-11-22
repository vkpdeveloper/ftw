package com.vkpdeveloper.ftw.otp

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OtpOnHomeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val venn = "<#>Your Venn Login verification code is: 712061\nPB4eZdEbMPO"

    private fun held() = OtpOnHome.current(context).value?.otp?.code

    @Before
    fun reset() {
        OtpOnHome.clear(context)
    }

    @Test
    fun `an older conversation the SMS app re-posts keeps the newer code`() {
        OtpOnHome.onMessage(context, "56161702", venn, now - 1_000L)
        OtpOnHome.onMessage(context, "AX-PAYTM", "Your Paytm OTP is 905532.", now - 270_000L)

        assertEquals("712061", held())
    }

    @Test
    fun `a newer code replaces the one held`() {
        OtpOnHome.onMessage(context, "AX-PAYTM", "Your Paytm OTP is 905532.", now - 270_000L)
        OtpOnHome.onMessage(context, "56161702", venn, now - 1_000L)

        assertEquals("712061", held())
    }

    @Test
    fun `once hidden, a re-posted older code or the same code stays away`() {
        OtpOnHome.onMessage(context, "56161702", venn, now - 1_000L)
        OtpOnHome.dismiss()
        OtpOnHome.onMessage(context, "56161702", venn, now - 1_000L)
        OtpOnHome.onMessage(context, "AX-PAYTM", "Your Paytm OTP is 905532.", now - 270_000L)

        assertNull(held())
    }

    @Test
    fun `a new code after one is hidden shows again`() {
        OtpOnHome.onMessage(context, "AX-PAYTM", "Your Paytm OTP is 905532.", now - 270_000L)
        OtpOnHome.dismiss()
        OtpOnHome.onMessage(context, "56161702", venn, now - 1_000L)

        assertEquals("712061", held())
    }
}
