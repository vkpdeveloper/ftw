package com.vkpdeveloper.ftw.notifications.history

import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.actions.ActionsConfig
import com.vkpdeveloper.ftw.actions.NotificationTools
import com.vkpdeveloper.ftw.actions.ScheduledAsk
import com.vkpdeveloper.ftw.actions.WritingStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NotificationHistoryTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun chat(vararg messages: Pair<String, String>, group: Boolean = false): Notification {
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("Me").build())
            .setConversationTitle(if (group) "Flat 4B" else null)
            .setGroupConversation(group)
        messages.forEachIndexed { i, (sender, text) ->
            style.addMessage(text, 1_000L * (i + 1), Person.Builder().setName(sender).build())
        }
        return NotificationCompat.Builder(context, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(messages.last().first)
            .setStyle(style)
            .build()
    }

    @Test
    fun aChatKeepsOneRowPerMessageEvenWhenRePosted() {
        val first = NotificationHistory.notesOf("com.whatsapp", "k1", chat("Priya" to "dinner on Friday?"))
        val again = NotificationHistory.notesOf(
            "com.whatsapp", "k1",
            chat("Priya" to "dinner on Friday?", "Priya" to "8 pm works?"),
        )
        assertEquals(listOf("dinner on Friday?"), first.map { it.text })
        assertEquals("Priya", first.single().sender)
        assertTrue(first.single().isMessage)
        // The re-post repeats the first message with the same identity, so the unique hash drops it.
        assertEquals(first.single().hash, again.first().hash)
        assertEquals(2, again.map { it.hash }.distinct().size)
    }

    @Test
    fun theUsersOwnRepliesAreMarkedAsTheirs() {
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("Me").build())
            .addMessage("7 or 7:30?", 1_000L, Person.Builder().setName("Priya").build())
            .addMessage("7 works", 2_000L, null as Person?)
        val notification = NotificationCompat.Builder(context, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setStyle(style)
            .build()
        val notes = NotificationHistory.notesOf("com.whatsapp", "k7", notification)
        assertEquals(listOf("Priya", NotificationHistory.ME), notes.map { it.sender })
    }

    @Test
    fun groupMessagesKeepTheGroupName() {
        val notes = NotificationHistory.notesOf("com.whatsapp", "k2", chat("Arun" to "who's in?", group = true))
        assertEquals("Flat 4B", notes.single().conversation)
        assertEquals("Arun", notes.single().sender)
        assertTrue(notes.single().isGroup)
    }

    @Test
    fun codesBankMessagesAndOngoingAreNeverKept() {
        val otp = NotificationCompat.Builder(context, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("AX-HDFCBK")
            .setContentText("123456 is your OTP for login. Do not share it with anyone.")
            .build()
        assertTrue(NotificationHistory.notesOf("com.google.android.apps.messaging", "k3", otp).isEmpty())

        val music = NotificationCompat.Builder(context, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Song")
            .setOngoing(true)
            .build()
        assertTrue(NotificationHistory.notesOf("com.spotify.music", "k4", music).isEmpty())

        val parcel = NotificationCompat.Builder(context, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Your order is out for delivery")
            .setContentText("Arriving by 6 pm")
            .build()
        val kept = NotificationHistory.notesOf("in.amazon.mShop.android.shopping", "k5", parcel)
        assertEquals("Your order is out for delivery", kept.single().conversation)
        assertFalse(kept.single().isMessage)
    }

    @Test
    fun searchNeedsEveryWord() {
        val note = NotificationHistory.notesOf("com.whatsapp", "k6", chat("Rahul" to "14, 3rd Cross, HAL 2nd Stage")).single()
        assertTrue(NotificationTools.matches(note, "rahul cross"))
        assertFalse(NotificationTools.matches(note, "rahul koramangala"))
    }

    @Test
    fun actionsConfigSurvivesConfigJson() {
        val config = ActionsConfig(
            historyDays = 30,
            historyExcluded = setOf("com.instagram.android"),
            letImportantThrough = true,
            alwaysLetThrough = listOf("Amma", "OTP"),
            batchTimes = listOf("18:00", "12:30", "25:00"),
            writing = WritingStyle(friends = "lowercase, short", neverSay = listOf("Kindly")),
            scheduled = listOf(ScheduledAsk("a", "weekly spending", setOf(1), 20, 0)),
        )
        val back = ActionsConfig.fromJson(config.toJson())
        assertEquals(config.copy(batchTimes = listOf("12:30", "18:00")), back)
        assertEquals(7, ActionsConfig.fromJson(null).historyDays)
    }
}
