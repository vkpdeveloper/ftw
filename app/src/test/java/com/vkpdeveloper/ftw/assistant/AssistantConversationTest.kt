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
    fun `late replies and several inactive days cannot restore expired context`() {
        var now = time("2026-09-21 05:59:59")
        val store = AssistantConversation(now = { now }, zone = { zone })
        val previousDay = store.snapshot().day
        now = time("2026-09-21 06:00:00")
        store.append(previousDay, "turn on flashlight", "Flashlight on")
        assertTrue(store.snapshot().messages.isEmpty())
        store.append(store.snapshot().day, "2+2", "4")
        now = time("2026-09-25 10:00:00")
        assertTrue(store.snapshot().messages.isEmpty())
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
        val store = AssistantConversation(now = { now }, zone = { timezone })
        store.append(store.snapshot().day, "2+2", "4")
        timezone = TimeZone.getTimeZone("America/New_York")
        assertTrue(store.snapshot().messages.isEmpty())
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
    fun `history bounds keep recent complete pairs`() {
        val store = AssistantConversation()
        val day = store.snapshot().day
        repeat(150) { store.append(day, "question $it", "answer $it") }
        val messages = store.snapshot().messages
        assertEquals(200, messages.size)
        assertEquals("question 50", messages.first().text)
        assertEquals("answer 149", messages.last().text)
        repeat(30) { store.append(day, "x".repeat(3000), "y".repeat(3000)) }
        val bounded = store.snapshot().messages
        assertTrue(bounded.sumOf { it.text.length } <= 48_000)
        assertEquals(0, bounded.size % 2)
        assertEquals("user", bounded.first().role)
        assertEquals("assistant", bounded.last().role)
    }
}
