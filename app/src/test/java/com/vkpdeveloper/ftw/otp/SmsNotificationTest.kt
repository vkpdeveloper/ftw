package com.vkpdeveloper.ftw.otp

import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SmsNotificationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val venn = "<#>Your Venn Login verification code is: 712061\nPB4eZdEbMPO"

    private fun builder() = NotificationCompat.Builder(context, "sms").setSmallIcon(android.R.drawable.sym_action_chat)

    @Test
    fun `reads the newest message of an SMS app's conversation`() {
        val sender = Person.Builder().setName("56161702").build()
        val notification = builder()
            .setStyle(
                NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
                    .addMessage("Earlier message", 1_000L, sender)
                    .addMessage(venn, 2_000L, sender),
            )
            .build()

        val sms = OtpOnHome.smsIn(notification)

        assertEquals(SmsInNotification("56161702", venn, 2_000L), sms)
        assertEquals(Otp("712061", "Venn"), OtpParser.parse(sms!!.sender, sms.body))
    }

    @Test
    fun `falls back to the title and text`() {
        val notification = builder().setContentTitle("AD-HDFCBK-S").setContentText("Your OTP is 551902.").setWhen(5_000L).build()

        assertEquals(SmsInNotification("AD-HDFCBK-S", "Your OTP is 551902.", 5_000L), OtpOnHome.smsIn(notification))
    }

    @Test
    fun `skips a group summary`() {
        val notification = builder().setContentText("2 new messages").setGroup("sms").setGroupSummary(true).build()

        assertNull(OtpOnHome.smsIn(notification))
    }

    @Test
    fun `finds no code in a notification Android has hidden`() {
        val notification: Notification = builder().setContentTitle("56161702").setContentText("Sensitive notification content hidden").build()

        val sms = OtpOnHome.smsIn(notification)!!
        assertNull(OtpParser.parse(sms.sender, sms.body))
    }
}
