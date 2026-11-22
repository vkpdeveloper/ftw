package com.vkpdeveloper.ftw.assistant

import java.text.SimpleDateFormat
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class AssistantConversationTest {
    private val zone = TimeZone.getTimeZone("Asia/Kolkata")

    private fun time(value: String, timezone: TimeZone = zone): Long =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss").apply { timeZone = timezone }.parse(value)!!.time

    @Test
    fun `history survives recreation and midnight but expires at exactly six`() {
        var saved = ""
        var now = time("2026-09-21 23:59:59")
        fun store() = AssistantConversation({ saved }, { saved = it }, { now }, { zone })
        val first = store()
        first.append(first.snapshot().day, "2+2", "4")
        now = time("2026-09-22 00:00:00")
        assertEquals(listOf("2+2", "4"), store().snapshot().messages.map { it.text })
        now = time("2026-09-22 05:59:59")
        assertEquals(2, store().snapshot().messages.size)
        now = time("2026-09-22 06:00:00")
        assertTrue(store().snapshot().messages.isEmpty())
        assertFalse(saved.contains("2+2"))
        assertTrue(store().snapshot().messages.isEmpty())
    }

    @Test
    fun `an open conversation keeps its day past six until it goes quiet`() {
        var now = time("2026-09-22 05:58:00")
        val open = AssistantConversation(now = { now }, zone = { zone })
        val day = open.snapshot().day
        open.append(day, "2+2", "4")
        now = time("2026-09-22 06:03:00")
        assertEquals(day, open.snapshot().day)
        open.append(day, "now add 15", "19")
        assertEquals(4, open.snapshot().messages.size)
        // Quiet for longer than the idle gap: the old day ends and stays gone.
        now = time("2026-09-22 06:14:00")
        assertTrue(open.snapshot().messages.isEmpty())
        open.append(day, "late", "reply")
        assertTrue(open.snapshot().messages.isEmpty())
        now = time("2026-09-25 10:00:00")
        assertTrue(open.snapshot().messages.isEmpty())
    }

    @Test
    fun `the next opening after six starts the new day`() {
        var saved = ""
        var now = time("2026-09-22 05:59:00")
        val closing = AssistantConversation({ saved }, { saved = it }, { now }, { zone })
        closing.append(closing.snapshot().day, "2+2", "4")
        now = time("2026-09-22 06:01:00")
        val next = AssistantConversation({ saved }, { saved = it }, { now }, { zone })
        assertTrue(next.snapshot().messages.isEmpty())
        // The bar still closing can't write yesterday back over the new day.
        closing.append(time("2026-09-21 06:00:00"), "late", "reply")
        next.append(next.snapshot().day, "hi", "hello")
        assertEquals(listOf("hi", "hello"), next.snapshot().messages.map { it.text })
    }

    @Test
    fun `six is wall clock time on spring and autumn daylight saving days`() {
        val timezone = TimeZone.getTimeZone("America/New_York")
        for (date in listOf("2026-03-08", "2026-11-01")) {
            val previousDate = if (date.contains("03-08")) "2026-03-07" else "2026-10-31"
            assertEquals(
                time("$previousDate 06:00:00", timezone),
                AssistantConversation.dayStart(time("$date 05:59:59", timezone), timezone),
            )
            assertEquals(
                time("$date 06:00:00", timezone),
                AssistantConversation.dayStart(time("$date 06:00:00", timezone), timezone),
            )
        }
    }

    @Test
    fun `timezone changes invalidate old local day`() {
        var timezone = zone
        val now = time("2026-09-21 10:00:00")
        var saved = ""
        fun store() = AssistantConversation({ saved }, { saved = it }, { now }, { timezone })
        store().run { append(snapshot().day, "2+2", "4") }
        timezone = TimeZone.getTimeZone("America/New_York")
        assertTrue(store().snapshot().messages.isEmpty())
    }

    @Test
    fun `corrupt persisted data starts a fresh conversation`() {
        var saved = "not json"
        val store = AssistantConversation({ saved }, { saved = it })
        assertTrue(store.snapshot().messages.isEmpty())
        store.append(store.snapshot().day, "2+2", "4")
        assertEquals(2, store.snapshot().messages.size)
    }

    @Test
    fun `a long day trims the oldest turns in jumps so the prompt head stays the same`() {
        val store = AssistantConversation()
        val day = store.snapshot().day
        val heads = mutableListOf<String>()
        repeat(250) {
            store.append(day, "question $it", "answer $it")
            heads += store.snapshot().messages.first().text
        }
        val messages = store.snapshot().messages
        assertTrue(messages.size <= AssistantConversation.MAX_TURNS * 2)
        assertEquals("answer 249", messages.last().text)
        // The head only moves at a trim, a few times over 250 turns, not every turn.
        assertTrue(heads.zipWithNext().count { (a, b) -> a != b } <= 6)
        repeat(30) { store.append(day, "x".repeat(3000), "y".repeat(3000)) }
        val bounded = store.snapshot().messages
        assertTrue(bounded.sumOf { it.text.length } <= AssistantConversation.MAX_CHARS)
        assertEquals(0, bounded.size % 2)
        assertEquals("user", bounded.first().role)
        // The newest turn is always kept whole.
        assertEquals("y".repeat(2000), bounded.last().text)
    }
}
