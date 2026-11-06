package com.vkpdeveloper.ftw.notifications.digest

import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDigestTest {
    private fun live(
        key: String,
        text: String,
        sender: String = "",
        conversation: String = sender,
        message: Boolean = false,
        group: Boolean = false,
        at: Long = 0,
    ) = NotificationHistory.Live(key, "pkg.$key", conversation, message, group, at, sender, text, null, null, "")

    @Test
    fun peopleThenDeadlinesNeverGroupsOrSales() {
        val priya = live("priya", "Are we still on for Friday?", "Priya", message = true, at = 1)
        val bill = live("bill", "Card bill of 18,240 due Monday", conversation = "HDFC Bank", at = 3)
        val group = live("group", "who has the stumps?", "Sunil", "Office cricket", message = true, group = true, at = 4)
        val sale = live("sale", "Flat 50% off, sale ends tonight", conversation = "Myntra", at = 5)
        val parcel = live("parcel", "Arriving by 6 pm", conversation = "Amazon", at = 6)
        val picked = NotificationDigest.candidates(listOf(sale, parcel, group, bill, priya))
        assertEquals(listOf("priya", "bill"), picked.map { it.key })
    }

    @Test
    fun modelLinesMapBackToTheirNotification() {
        val items = listOf(
            live("a", "7 or 7:30?", "Priya", message = true),
            live("b", "Need the deck by Thursday", "Arun", message = true),
        )
        val lines = NotificationDigest.parse("2|Arun wants the deck by Thursday\n9|made up\n1|Priya asked about Friday\nnone", items)
        assertEquals(listOf("b", "a"), lines.map { it.key })
        assertEquals("Arun wants the deck by Thursday", lines.first().text)
        assertTrue(lines.all { it.summarized })
        assertTrue(NotificationDigest.parse("none", items).isEmpty())
    }

    @Test
    fun draftsAreThreeCleanLines() {
        val drafts = NotificationReply.parseDrafts("1. \"Yes, 7 works\"\n- 7:30 is better for me\n\nCan I confirm tonight?\nOne more")
        assertEquals(listOf("Yes, 7 works", "7:30 is better for me", "Can I confirm tonight?"), drafts)
    }
}
