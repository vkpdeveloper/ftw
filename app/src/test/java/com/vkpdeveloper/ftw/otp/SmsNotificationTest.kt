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

    private fun conversation(vararg messages: Pair<String, Long>): Notification {
        val sender = Person.Builder().setName("56161702").build()
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
        for ((text, at) in messages) style.addMessage(text, at, sender)
        return builder().setStyle(style).build()
    }

    @Test
    fun `reads every message of an SMS app's conversation`() {
        val notification = conversation("Earlier message" to 1_000L, venn to 2_000L)

        assertEquals(
            listOf(SmsInNotification("56161702", "Earlier message", 1_000L), SmsInNotification("56161702", venn, 2_000L)),
            OtpOnHome.messagesIn(notification),
        )
        val sms = OtpOnHome.codeIn(notification)!!
        assertEquals(Otp("712061", "Venn"), OtpParser.parse(sms.sender, sms.body))
    }

    @Test
    fun `finds the newest code, even under a later message`() {
        val older = "<#>Your Venn Login verification code is: 104422\nPB4eZdEbMPO"
        val notification = conversation(older to 1_000L, venn to 2_000L, "Welcome back to Venn" to 3_000L)

        assertEquals(SmsInNotification("56161702", venn, 2_000L), OtpOnHome.codeIn(notification))
        assertNull(OtpOnHome.codeIn(conversation("Welcome back to Venn" to 3_000L)))
    }

    @Test
    fun `falls back to the title and text`() {
        val notification = builder().setContentTitle("AD-HDFCBK-S").setContentText("Your OTP is 551902.").setWhen(5_000L).build()

        assertEquals(SmsInNotification("AD-HDFCBK-S", "Your OTP is 551902.", 5_000L), OtpOnHome.codeIn(notification))
    }

    @Test
    fun `skips a group summary`() {
        val notification = builder().setContentText("Your OTP is 551902.").setGroup("sms").setGroupSummary(true).build()

        assertEquals(emptyList<SmsInNotification>(), OtpOnHome.messagesIn(notification))
    }

    @Test
    fun `finds no code in a notification Android has hidden`() {
        val notification = builder().setContentTitle("56161702").setContentText("Sensitive notification content hidden").build()

        assertNull(OtpOnHome.codeIn(notification))
    }
}
