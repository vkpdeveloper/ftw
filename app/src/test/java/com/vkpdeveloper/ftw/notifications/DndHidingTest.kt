package com.vkpdeveloper.ftw.notifications

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
import android.app.NotificationManager.Policy.PRIORITY_SENDERS_ANY
import android.app.NotificationManager.Policy.PRIORITY_SENDERS_CONTACTS
import android.app.NotificationManager.Policy.PRIORITY_SENDERS_STARRED
import com.vkpdeveloper.ftw.notifications.DndHiding.Sender
import com.vkpdeveloper.ftw.notifications.DndHiding.SenderRules
import com.vkpdeveloper.ftw.notifications.DndHiding.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DndHidingTest {
    private val own = "com.vkpdeveloper.ftw"
    private val now = 1_800_000_000_000L
    private val longAgo = now - 60_000L
    private val justNow = now - 100L

    /** Android's own default: calls and messages from starred contacts. */
    private val starredOnly = SenderRules(callsFrom = PRIORITY_SENDERS_STARRED, messagesFrom = PRIORITY_SENDERS_STARRED)
    private val contacts = mapOf("tel:star" to Sender.STARRED, "tel:friend" to Sender.CONTACT)
    private val lookUp = { people: List<String> -> people.maxOf { contacts[it] ?: Sender.STRANGER } }

    private fun shown(
        key: String,
        pkg: String = "com.chat",
        groupKey: String? = null,
        isSummary: Boolean = false,
        isAutoSummary: Boolean = false,
        sticky: Boolean = false,
        allowedByDnd: Boolean = false,
        hiddenByAndroid: Boolean = false,
        showsCode: Boolean = false,
        people: List<String> = emptyList(),
        postedAt: Long = longAgo,
        wasHidden: Boolean = false,
    ) = Shown(key, pkg, groupKey, isSummary, isAutoSummary, sticky, allowedByDnd, hiddenByAndroid, showsCode, people, postedAt, wasHidden)

    private fun decide(
        vararg shown: Shown,
        filter: Int = INTERRUPTION_FILTER_PRIORITY,
        rules: SenderRules? = starredOnly,
        lookUp: (List<String>) -> Sender? = this.lookUp,
    ) = DndHiding.decide(filter, rules, shown.toList(), own, now, lookUp)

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
            shown("already hidden by Android", hiddenByAndroid = true),
        )
        assertEquals(listOf("silenced"), keys)
    }

    @Test
    fun `an SMS with a code stays, and so does its summary`() {
        val keys = hide(
            shown("sms summary", pkg = "com.sms", groupKey = "sms", isSummary = true),
            shown("code", pkg = "com.sms", groupKey = "sms", showsCode = true),
            shown("code, back from a hide", pkg = "com.sms", groupKey = "sms", showsCode = true, wasHidden = true),
            shown("bank alert", pkg = "com.sms", groupKey = "sms"),
        )
        assertEquals(listOf("bank alert"), keys)
    }

    @Test
    fun `a new notification is hidden at once unless its sender could still get through`() {
        val decision = decide(
            shown("no sender", postedAt = justNow),
            shown("stranger", people = listOf("tel:555"), postedAt = justNow),
            shown("named only", people = listOf("name:Sam"), postedAt = justNow),
            shown("starred", people = listOf("tel:555", "tel:star"), postedAt = now - 500),
            shown("starred, back from a snooze", people = listOf("tel:star"), postedAt = justNow, wasHidden = true),
            shown("starred, allowed", people = listOf("tel:star"), postedAt = justNow, allowedByDnd = true),
            shown("starred, settled", people = listOf("tel:star")),
        )
        assertEquals(listOf("no sender", "stranger", "named only", "starred, back from a snooze", "starred, settled"), decision.hide)
        assertEquals(now - 500 + DndHiding.SETTLE_MS, decision.recheckAt)
        assertNull(decide(shown("settled")).recheckAt)
    }

    @Test
    fun `a sender FTW can't check waits for Android`() {
        val person = shown("sms", people = listOf("tel:555"), postedAt = justNow)
        assertEquals(emptyList<String>(), decide(person, lookUp = { null }).hide)
        assertEquals(emptyList<String>(), decide(person, rules = null).hide)
    }

    @Test
    fun `the sender only matters when DND lets in contacts or starred contacts`() {
        val people = listOf("tel:friend")
        fun mayPass(filter: Int = INTERRUPTION_FILTER_PRIORITY, calls: Int? = null, messages: Int? = null) =
            DndHiding.mayPassOnSender(filter, SenderRules(calls, messages), people, lookUp)

        assertTrue(mayPass(messages = PRIORITY_SENDERS_CONTACTS))
        assertTrue(mayPass(calls = PRIORITY_SENDERS_CONTACTS, messages = PRIORITY_SENDERS_STARRED))
        assertFalse(mayPass(calls = PRIORITY_SENDERS_STARRED, messages = PRIORITY_SENDERS_STARRED))
        assertFalse(mayPass(messages = PRIORITY_SENDERS_ANY))
        assertFalse(mayPass())
        for (filter in listOf(INTERRUPTION_FILTER_ALARMS, INTERRUPTION_FILTER_NONE)) {
            assertFalse(mayPass(filter, messages = PRIORITY_SENDERS_CONTACTS))
        }
        assertFalse(DndHiding.mayPassOnSender(INTERRUPTION_FILTER_PRIORITY, starredOnly, emptyList(), lookUp))
    }

    @Test
    fun `contacts are only read when the answer depends on them`() {
        var looked = 0
        val counting = { people: List<String> -> looked++; lookUp(people) }
        decide(
            shown("old", people = listOf("tel:star")),
            shown("allowed", people = listOf("tel:star"), postedAt = justNow, allowedByDnd = true),
            shown("no sender", postedAt = justNow),
            lookUp = counting,
        )
        decide(shown("anyone", people = listOf("tel:star"), postedAt = justNow), rules = SenderRules(null, PRIORITY_SENDERS_ANY), lookUp = counting)
        assertEquals(0, looked)
        decide(shown("new", people = listOf("tel:star"), postedAt = justNow), lookUp = counting)
        assertEquals(1, looked)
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
            shown("sms from a starred contact", groupKey = "sms", people = listOf("tel:star"), postedAt = justNow),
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
