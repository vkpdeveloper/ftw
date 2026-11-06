package com.vkpdeveloper.ftw.reminders

import com.vkpdeveloper.ftw.actions.DrawerActionGrammar
import com.vkpdeveloper.ftw.profiles.ProfileRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class RemindersTest {
    @Test
    fun typedRemindersSplitTheTaskFromTheWhen() {
        assertEquals(
            DrawerActionGrammar.Request.Remind("buy milk", "office", leaving = true),
            DrawerActionGrammar.parse("remind me to buy milk when I leave the office"),
        )
        assertEquals(
            DrawerActionGrammar.Request.Remind("call the plumber", "home", leaving = false),
            DrawerActionGrammar.parse("Remind me to call the plumber when I get home"),
        )
        assertEquals(
            DrawerActionGrammar.Request.Remind("pay rent tomorrow 9am", null, leaving = false),
            DrawerActionGrammar.parse("remind me to pay rent tomorrow 9am"),
        )
    }

    @Test
    fun officeAndWorkFindTheSamePlace() {
        val places = listOf(ProfileRule.Place(1.0, 2.0, 150, "Home"), ProfileRule.Place(3.0, 4.0, 200, "Office"))
        assertEquals("Office", Reminders.pickPlace(places, "work")?.label)
        assertEquals("Office", Reminders.pickPlace(places, "the office")?.label)
        assertEquals("Home", Reminders.pickPlace(places, "home")?.label)
        assertNull(Reminders.pickPlace(places, "gym"))
        assertEquals("When you leave Office", ReminderPlace(3.0, 4.0, 200, "Office", leaving = true).phrase)
        assertEquals("When you get home", ReminderPlace(1.0, 2.0, 150, "Home", leaving = false).phrase)
    }

    @Test
    fun tonightAfterNineIsTomorrowNight() {
        val at = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 7, 22, 15, 0) }.timeInMillis
        val next = Calendar.getInstance().apply { timeInMillis = Reminders.nextAt(at, 21, 0) }
        assertEquals(8, next.get(Calendar.DAY_OF_MONTH))
        assertEquals(21, next.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun remindersSurviveStorage() {
        val reminder = Reminder(
            title = "Buy milk",
            pkg = "in.org.npci.upiapp",
            place = ReminderPlace(1.5, 2.5, 120, "Office", leaving = true),
            taskId = "t1",
            taskDate = "2026-11-07",
        )
        assertEquals(reminder, Reminder.fromJson(reminder.toJson()))
        val timed = Reminder(title = "Call mom", at = 1_800_000_000_000)
        assertEquals(timed, Reminder.fromJson(timed.toJson()))
    }
}
