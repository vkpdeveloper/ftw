package com.vkpdeveloper.ftw.habits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitLineTest {

    // A Sunday.
    private val today = "2026-11-01"

    private fun parse(text: String) = HabitLine.parse(text, today)

    @Test
    fun `plain words are the name and default to every day`() {
        val p = parse("walk the dog")
        assertEquals("walk the dog", p.name)
        assertEquals(HabitDefinition.ALL_DAYS, p.days)
        assertNull(p.doneBy)
        assertNull(p.startDate)
        assertFalse(p.ask)
        assertTrue(p.rules.isEmpty())
    }

    @Test
    fun `full line sets every field`() {
        val p = parse("read 20 pages weekdays by 9pm from tomorrow ask")
        assertEquals("read 20 pages", p.name)
        assertEquals(setOf(1, 2, 3, 4, 5), p.days)
        assertEquals("21:00", p.doneBy)
        assertEquals("2026-11-02", p.startDate)
        assertTrue(p.ask)
    }

    @Test
    fun `rule ranges point at the typed phrases`() {
        val text = "read weekdays by 9 pm"
        val p = parse(text)
        assertEquals(listOf("weekdays", "by 9 pm"), p.rules.map { text.substring(it.first, it.last + 1) })
    }

    @Test
    fun `day lists, ranges and except`() {
        assertEquals(setOf(1, 3, 5), parse("gym mon wed fri").days)
        assertEquals(setOf(1, 4), parse("call home on mondays and thursdays").days)
        assertEquals(setOf(1, 3, 5), parse("gym mon, wed & fri").days)
        assertEquals((1..5).toSet(), parse("lift mon-fri").days)
        assertEquals(setOf(6, 7), parse("hike weekends").days)
        assertEquals((1..6).toSet(), parse("stretch every day except sun").days)
        assertEquals((1..5).toSet(), parse("stretch daily except sat and sun").days)
        assertEquals("stretch", parse("stretch every day except sun").name)
    }

    @Test
    fun `joiners and prefixes stay in the name without a day`() {
        assertEquals("salt and pepper", parse("salt and pepper").name)
        assertEquals("turn on lights", parse("turn on lights").name)
        assertEquals("every little thing", parse("every little thing").name)
    }

    @Test
    fun `times need am, pm or minutes`() {
        assertEquals("21:30", parse("journal before 21:30").doneBy)
        assertEquals("21:30", parse("journal by 9:30pm").doneBy)
        assertEquals("21:00", parse("journal by 9 pm").doneBy)
        assertEquals("00:00", parse("journal by 12am").doneBy)
        assertEquals("12:00", parse("lunch walk by noon").doneBy)
        val bare = parse("journal by 9")
        assertNull(bare.doneBy)
        assertEquals("journal by 9", bare.name)
        assertNull(parse("journal by 13pm").doneBy)
    }

    @Test
    fun `start dates`() {
        assertEquals("2026-11-02", parse("run from tomorrow").startDate)
        assertNull(parse("run from today").startDate)
        assertEquals("2026-11-03", parse("run from 3 nov").startDate)
        assertEquals("2026-11-03", parse("run starting nov 3").startDate)
        assertEquals("2026-11-03", parse("run from 3rd november").startDate)
        // Already past this year: next year.
        assertEquals("2027-10-01", parse("run from 1 oct").startDate)
        // A weekday is the next one after today, never today.
        assertEquals("2026-11-02", parse("run from monday").startDate)
        assertEquals("2026-11-08", parse("run from sunday").startDate)
        assertNull(parse("run from 31 nov").startDate)
        assertEquals("start the day with water", parse("start the day with water").name)
    }

    @Test
    fun `ask only counts at the end`() {
        assertFalse(parse("ask mom how she is").ask)
        assertEquals("ask mom how she is", parse("ask mom how she is").name)
        val tail = parse("journal ask by 9pm")
        assertTrue(tail.ask)
        assertEquals("journal", tail.name)
    }

    @Test
    fun `quotes keep rule words in the name`() {
        val p = parse("\"sunday reset\" every sun")
        assertEquals("sunday reset", p.name)
        assertEquals(setOf(7), p.days)
        assertEquals(listOf(0..13), p.quotes)
        assertEquals("by 9pm club", parse("“by 9pm club”").name)
        // Unclosed quote runs to the end while typing.
        assertEquals("daily", parse("\"daily").name)
    }

    @Test
    fun `labels`() {
        assertEquals("Every day", HabitLine.daysLabel((1..7).toSet()))
        assertEquals("Weekdays", HabitLine.daysLabel((1..5).toSet()))
        assertEquals("Weekends", HabitLine.daysLabel(setOf(6, 7)))
        assertEquals("Every day but Sun", HabitLine.daysLabel((1..6).toSet()))
        assertEquals("Mon, Wed, Fri", HabitLine.daysLabel(setOf(5, 1, 3)))
        assertEquals("9:00 pm", HabitLine.timeLabel("21:00"))
        assertEquals("12:00 am", HabitLine.timeLabel("00:00"))
        assertEquals("12:30 pm", HabitLine.timeLabel("12:30"))
        assertEquals("Today", HabitLine.startLabel(null, today))
        assertEquals("Tomorrow, 2 Nov", HabitLine.startLabel("2026-11-02", today))
        assertEquals("Tue, 10 Nov", HabitLine.startLabel("2026-11-10", today))
    }
}
