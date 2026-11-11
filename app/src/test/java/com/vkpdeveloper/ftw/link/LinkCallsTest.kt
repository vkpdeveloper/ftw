package com.vkpdeveloper.ftw.link

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LinkCallsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val own = context.packageName

    private fun incoming(person: Person): Notification {
        val intent = PendingIntent.getBroadcast(context, 0, Intent("test"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, "calls")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setCategory(Notification.CATEGORY_CALL)
            .setStyle(Notification.CallStyle.forIncomingCall(person, intent, intent))
            .build()
    }

    private fun plain(title: String, category: String? = Notification.CATEGORY_CALL) =
        Notification.Builder(context, "calls")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setCategory(category)
            .setContentTitle(title)
            .setContentText("Incoming call")
            .build()

    @Test
    fun callScreenThatIsNotTheDialerNamesTheCaller() {
        val person = Person.Builder().setName("Mom").setUri("tel:%2B919876543210").build()
        assertEquals(
            LinkCalls.Caller("Mom", "+919876543210"),
            LinkCalls.callerOf(incoming(person), "com.android.incallui", own),
        )
    }

    @Test
    fun whatsAppCallNamesTheCaller() {
        val person = Person.Builder().setName("Rahul").build()
        assertEquals(LinkCalls.Caller("Rahul", null), LinkCalls.callerOf(incoming(person), "com.whatsapp", own))
    }

    @Test
    fun numberWrappedInDirectionMarksIsANumber() {
        assertEquals(
            LinkCalls.Caller(null, "+91 98765 43210"),
            LinkCalls.callerOf(plain("‪+91 98765 43210‬"), "com.google.android.dialer", own),
        )
    }

    @Test
    fun otherNotificationsAndOurOwnAreIgnored() {
        assertNull(LinkCalls.callerOf(plain("Lunch?", Notification.CATEGORY_MESSAGE), "com.whatsapp", own))
        assertNull(LinkCalls.callerOf(plain("Ringing"), own, own))
    }
}
