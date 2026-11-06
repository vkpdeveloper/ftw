package com.vkpdeveloper.ftw.briefs

import com.vkpdeveloper.ftw.homeline.HomeLineItem
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.homeline.HomeLineRules
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BriefsTest {
    private fun at(month: Int, day: Int, hour: Int): Long = Calendar.getInstance().apply {
        clear()
        set(2026, month, day, hour, 0)
    }.timeInMillis

    @Test
    fun `home line shows the most pressing item that is not hidden or off`() {
        val now = 1_000L
        val bill = HomeLineItem("bill:1", HomeLineKind.BILL, "Card bill due tomorrow", 55, now + 10)
        val spend = HomeLineItem("spend:1", HomeLineKind.SPEND, "Food is up", 40, now + 10)
        val old = HomeLineItem("bill:0", HomeLineKind.BILL, "Old", 99, now)
        assertEquals(bill, HomeLineRules.pick(listOf(spend, bill, old), emptyMap(), emptyList(), now))
        assertEquals(spend, HomeLineRules.pick(listOf(spend, bill), mapOf("bill:1" to now + 10), emptyList(), now))
        assertEquals(spend, HomeLineRules.pick(listOf(spend, bill), emptyMap(), listOf("bill"), now))
        assertNull(HomeLineRules.pick(listOf(spend, bill), emptyMap(), listOf("bill", "spend"), now))
    }

    @Test
    fun `morning lines keep facts in order and stop at five`() {
        val lines = BriefLines.morning(
            DayFacts(
                events = "Today: 10:30 am Standup",
                openTasks = listOf("Call bank", "Gym", "Pay rent", "Email Ana"),
                habitsLeft = listOf("Read"),
                bills = listOf("Card bill ₹12,345 due tomorrow", "Netflix ₹649 renews Tue", "third"),
                pace = "At this pace, ₹90,000 this month, ₹30,000 over plan.",
            ),
        )
        assertEquals(
            listOf(
                "Today: 10:30 am Standup",
                "4 tasks today: Call bank, Gym, Pay rent",
                "Habits: Read",
                "Card bill ₹12,345 due tomorrow",
                "Netflix ₹649 renews Tue",
            ),
            lines,
        )
        assertEquals(emptyList<String>(), BriefLines.morning(DayFacts()))
    }

    @Test
    fun `evening lines count the day`() {
        val lines = BriefLines.evening(DayFacts(openTasks = listOf("Gym"), doneTasks = 3, habitsDone = 2, deepMinutesToday = 95))
        assertEquals(listOf("3 of 4 tasks done", "Every habit done", "1 h 35 min in deep mode"), lines)
    }

    @Test
    fun `model lines lose bullets, numbers and long dashes`() {
        assertEquals(listOf("Two tasks today", "Read, then rest"), LifeAi.lines("1. Two tasks today\n\n- Read — then rest", 5))
    }

    @Test
    fun `the week review is due Sunday evening and Monday`() {
        val sundayNoon = at(Calendar.NOVEMBER, 8, 12)
        val sundayEvening = at(Calendar.NOVEMBER, 8, 19)
        val monday = at(Calendar.NOVEMBER, 9, 9)
        val tuesday = at(Calendar.NOVEMBER, 10, 9)
        val weekStart = at(Calendar.NOVEMBER, 2, 0)
        assertNull(WeekReview.dueWeek(sundayNoon))
        assertEquals(weekStart, WeekReview.dueWeek(sundayEvening))
        assertEquals(weekStart, WeekReview.dueWeek(monday))
        assertNull(WeekReview.dueWeek(tuesday))
        assertEquals("2026-45", WeekReview.weekId(weekStart))
    }
}
