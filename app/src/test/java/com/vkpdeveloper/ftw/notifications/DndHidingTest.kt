package com.vkpdeveloper.ftw.notifications

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
import com.vkpdeveloper.ftw.notifications.DndHiding.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DndHidingTest {
    private val own = "com.vkpdeveloper.ftw"
    private val now = 1_800_000_000_000L
    private val longAgo = now - 60_000L

    private fun shown(
        key: String,
        pkg: String = "com.chat",
        groupKey: String? = null,
        isSummary: Boolean = false,
        isAutoSummary: Boolean = false,
        sticky: Boolean = false,
        allowedByDnd: Boolean = false,
        postedAt: Long = longAgo,
        wasHidden: Boolean = false,
    ) = Shown(key, pkg, groupKey, isSummary, isAutoSummary, sticky, allowedByDnd, postedAt, wasHidden)

    private fun decide(vararg shown: Shown, filter: Int = INTERRUPTION_FILTER_PRIORITY) =
        DndHiding.decide(filter, shown.toList(), own, now)

    private fun hide(vararg shown: Shown, filter: Int = INTERRUPTION_FILTER_PRIORITY) =
        decide(*shown, filter = filter).hide

    @Test
    fun `nothing is hidden while DND is off or unknown`() {
        assertEquals(emptyList<String>(), hide(shown("a"), filter = INTERRUPTION_FILTER_ALL))
        assertEquals(emptyList<String>(), hide(shown("a"), filter = INTERRUPTION_FILTER_UNKNOWN))
    }

    @Test
    fun `every DND level hides what it silences`() {
        for (filter in listOf(INTERRUPTION_FILTER_PRIORITY, INTERRUPTION_FILTER_ALARMS, INTERRUPTION_FILTER_NONE)) {
            assertEquals(listOf("a"), hide(shown("a"), filter = filter))
        }
    }

    @Test
    fun `exceptions, ongoing ones and FTW's own stay`() {
        val keys = hide(
            shown("silenced"),
            shown("starred contact", allowedByDnd = true),
            shown("music", sticky = true),
            shown("own", pkg = own),
        )
        assertEquals(listOf("silenced"), keys)
    }

    @Test
    fun `a new notification waits for Android's contact check, one coming back does not`() {
        val decision = decide(
            shown("just posted", postedAt = now - 500),
            shown("back from a snooze", postedAt = now - 500, wasHidden = true),
            shown("allowed, just posted", postedAt = now - 100, allowedByDnd = true),
        )
        assertEquals(listOf("back from a snooze"), decision.hide)
        assertEquals(now - 500 + DndHiding.SETTLE_MS, decision.recheckAt)
        assertNull(decide(shown("settled")).recheckAt)
    }

    @Test
    fun `a summary goes only when all its children go`() {
        val keys = hide(
            shown("mail summary", groupKey = "mail", isSummary = true),
            shown("mail 1", groupKey = "mail"),
            shown("mail 2", groupKey = "mail"),
            shown("chat summary", groupKey = "chat", isSummary = true),
            shown("chat from a stranger", groupKey = "chat"),
            shown("chat from a starred contact", groupKey = "chat", allowedByDnd = true),
            shown("sms summary", groupKey = "sms", isSummary = true),
            shown("sms just posted", groupKey = "sms", postedAt = now - 100),
        )
        assertEquals(listOf("mail summary", "mail 1", "mail 2", "chat from a stranger"), keys)
    }

    @Test
    fun `a summary whose children are already hidden goes too`() {
        assertEquals(listOf("summary"), hide(shown("summary", groupKey = "mail", isSummary = true)))
    }

    @Test
    fun `Android's own group summary is left for Android to remove`() {
        val keys = hide(
            shown("auto summary", groupKey = "ranker", isSummary = true, isAutoSummary = true),
            shown("1", groupKey = "ranker"),
            shown("2", groupKey = "ranker"),
        )
        assertEquals(listOf("1", "2"), keys)
    }

    @Test
    fun `hides end together on the next mark, never too soon`() {
        val chunk = DndHiding.HIDE_CHUNK_MS
        val mark = now - now % chunk
        assertEquals(chunk - 1_000, DndHiding.hideFor(mark + 1_000))
        assertEquals(chunk, DndHiding.hideFor(mark))
        // Under a minute from the mark: roll over to the one after.
        assertEquals(chunk + 30_000, DndHiding.hideFor(mark + chunk - 30_000))
        for (offset in listOf(0L, 1L, 59_999L, chunk - 1)) {
            val at = mark + offset
            assertEquals(0L, (at + DndHiding.hideFor(at)) % chunk)
            assertTrue(DndHiding.hideFor(at) >= DndHiding.MIN_HIDE_MS)
        }
    }
}
