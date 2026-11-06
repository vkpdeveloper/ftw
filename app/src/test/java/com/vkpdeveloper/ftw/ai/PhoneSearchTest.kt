package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.answer.PhoneSearch
import com.vkpdeveloper.ftw.notifications.history.HistoryNote
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneSearchTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 11, 7, 10, 0).atZone(zone).toInstant().toEpochMilli()

    private fun note(sender: String, conversation: String, at: LocalDateTime) = HistoryNote(
        pkg = "com.whatsapp", conversation = conversation, sender = sender, text = "see you at 8",
        postedAt = at.atZone(zone).toInstant().toEpochMilli(), isMessage = true, isGroup = false,
        category = "msg", key = "k", shortcutId = "", hash = "h",
    )

    @Test
    fun `says app, who and when like a person would`() {
        assertEquals("WhatsApp, Priya, 9:12 am", PhoneSearch.line("WhatsApp", note("Priya", "Priya", LocalDateTime.of(2026, 11, 7, 9, 12)), now, zone))
        assertEquals("WhatsApp, Priya, Tue 9:12 pm", PhoneSearch.line("WhatsApp", note("Priya", "Priya", LocalDateTime.of(2026, 11, 3, 21, 12)), now, zone))
        assertEquals("WhatsApp, Family, 20 Oct", PhoneSearch.line("WhatsApp", note("", "Family", LocalDateTime.of(2026, 10, 20, 8, 0)), now, zone))
        // An app that names itself as the title doesn't say it twice.
        assertEquals("Swiggy, 9:12 am", PhoneSearch.line("Swiggy", note("", "Swiggy", LocalDateTime.of(2026, 11, 7, 9, 12)), now, zone))
    }
}
