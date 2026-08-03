package com.vkpdeveloper.ftw.habits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two numbers home prints. A habit is a lifetime tally — missing a day
 * costs that day and nothing else — so the regressions worth guarding are
 * "a reset crept back in", "off-days leaked into a counter", and "elapsed
 * counted from the config startDate instead of the first real check-in".
 *
 * 2026-07-06 is a Monday; every date below is anchored to that week.
 */
class HabitProgressTest {

    private val everyDay = HabitDefinition.ALL_DAYS
    private val weekdays = setOf(1, 2, 3, 4, 5)

    @Test
    fun `elapsed counts today, done counts taps`() {
        val habit = habit(startDate = "2026-07-06", days = everyDay)
        val state = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-06"), tapped("2026-07-07")),
            today = "2026-07-09",
        )
        assertEquals(2, state.doneDays)
        assertEquals(4, state.elapsedDays) // Mon..Thu inclusive
        assertFalse(state.isDoneToday)
        assertTrue(state.canTapToday)
    }

    @Test
    fun `today counts as done as soon as it is tapped`() {
        val habit = habit(startDate = "2026-07-06", days = everyDay)
        val state = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-06")),
            today = "2026-07-06",
        )
        assertEquals(1, state.doneDays)
        assertEquals(1, state.elapsedDays)
        assertTrue(state.isDoneToday)
        assertFalse(state.canTapToday)
    }

    @Test
    fun `a long gap does not reset either counter`() {
        // The old engine started a fresh cycle after a second miss. Nothing
        // resets now: 40 days later the two taps are still on the board.
        val habit = habit(startDate = "2026-07-06", days = everyDay)
        val state = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-06"), tapped("2026-07-07")),
            today = "2026-08-14",
        )
        assertEquals(2, state.doneDays)
        assertEquals(40, state.elapsedDays)
    }

    @Test
    fun `passing 21 days keeps counting up`() {
        val habit = habit(startDate = "2026-07-06", days = everyDay)
        val taps = (0 until 30).map { tapped(HabitDay.addDays("2026-07-06", it)) }
        val state = HabitProgress.evaluate(habit, taps, today = "2026-08-04")
        assertEquals(30, state.doneDays)
        assertEquals(30, state.elapsedDays)
    }

    @Test
    fun `off-days count toward neither tally and cannot be tapped`() {
        val habit = habit(startDate = "2026-07-06", days = weekdays)
        // Saturday.
        val weekend = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-06"), tapped("2026-07-07")),
            today = "2026-07-11",
        )
        assertEquals(2, weekend.doneDays)
        assertEquals(5, weekend.elapsedDays) // Mon..Fri; Sat is off
        assertFalse(weekend.canTapToday)

        // A stray check-in on an off-day (hand-edited habit.json) is ignored.
        val stray = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-06"), tapped("2026-07-11")),
            today = "2026-07-13",
        )
        assertEquals(1, stray.doneDays)
        assertEquals(6, stray.elapsedDays) // Mon..Fri + the next Monday
    }

    @Test
    fun `legacy graced rows are not done days`() {
        val habit = habit(startDate = "2026-07-06", days = everyDay)
        val state = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-06"), graced("2026-07-07")),
            today = "2026-07-08",
        )
        assertEquals(1, state.doneDays)
        assertEquals(3, state.elapsedDays)
    }

    @Test
    fun `a check-in earlier than the start date anchors the tally`() {
        // Can happen before HabitsRepository.alignStartDates catches up, or
        // from a hand-edited habit.json. The earliest done day wins either way.
        val habit = habit(startDate = "2026-07-06", days = everyDay)
        val state = HabitProgress.evaluate(
            habit,
            checkIns = listOf(tapped("2026-07-01"), tapped("2026-07-06")),
            today = "2026-07-06",
        )
        assertEquals(2, state.doneDays)
        assertEquals(6, state.elapsedDays) // 1 Jul → 6 Jul inclusive
    }

    @Test
    fun `a habit that has not started yet is blank and untappable`() {
        val habit = habit(startDate = "2026-07-20", days = everyDay)
        val state = HabitProgress.evaluate(habit, checkIns = emptyList(), today = "2026-07-06")
        assertEquals(0, state.doneDays)
        assertEquals(0, state.elapsedDays)
        assertFalse(state.canTapToday)
    }

    @Test
    fun `elapsed runs from the first day marked done, not the config start date`() {
        // The real case: habit created 18 May, first actually marked 9 July.
        // Elapsed must be 26 (9 Jul → 3 Aug), not 78 (18 May → 3 Aug).
        val habit = habit(startDate = "2026-05-18", days = everyDay)
        val taps = (0 until 26).map { tapped(HabitDay.addDays("2026-07-09", it)) }
        val state = HabitProgress.evaluate(habit, taps, today = "2026-08-03")
        assertEquals(26, state.doneDays)
        assertEquals(26, state.elapsedDays)
    }

    @Test
    fun `an untouched habit shows nothing but is still tappable`() {
        val habit = habit(startDate = "2026-05-18", days = everyDay)
        val state = HabitProgress.evaluate(habit, checkIns = emptyList(), today = "2026-08-03")
        assertEquals(0, state.doneDays)
        assertEquals(0, state.elapsedDays)
        assertTrue(state.canTapToday)
    }

    @Test
    fun `firstDoneDate ignores graced rows`() {
        val checkIns = listOf(
            graced("2026-07-07"),   // legacy, not a real tap
            tapped("2026-07-09"),
            tapped("2026-07-10"),
        )
        assertEquals("2026-07-09", HabitProgress.firstDoneDate(checkIns))
        assertEquals(null, HabitProgress.firstDoneDate(listOf(graced("2026-07-07"))))
    }

    private fun habit(startDate: String, days: Set<Int>) = HabitDefinition(
        id = "h1",
        name = "meditate",
        startDate = startDate,
        daysOfWeek = days,
    )

    private fun tapped(date: String) = HabitCheckInEntity(
        habitId = "h1",
        date = date,
        type = HabitCheckInEntity.TYPE_TAPPED,
        createdAt = 0L,
    )

    private fun graced(date: String) = HabitCheckInEntity(
        habitId = "h1",
        date = date,
        type = HabitCheckInEntity.TYPE_GRACED,
        createdAt = 0L,
    )
}
