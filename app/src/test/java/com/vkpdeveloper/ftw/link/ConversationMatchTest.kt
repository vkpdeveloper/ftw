package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.ConversationMatch.Person
import com.vkpdeveloper.ftw.link.ConversationMatch.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMatchTest {
    private val riya = Person("+91 98450 12345", "Riya")
    private val dev = Person("9845011111", "Dev")

    @Test
    fun `one person's thread takes their notification by name, number or tel address`() {
        assertTrue(ConversationMatch.matches(listOf(riya), Shown(title = "Riya")))
        assertTrue(ConversationMatch.matches(listOf(riya), Shown(title = "+919845012345")))
        assertTrue(ConversationMatch.matches(listOf(riya), Shown(title = "", senders = listOf("Riya", "tel:+919845012345"))))
        assertTrue(ConversationMatch.matches(listOf(riya), Shown(title = "", senders = listOf("tel:%2B919845012345"))))
        assertTrue(ConversationMatch.matches(listOf(Person("9845012345")), Shown(title = "98450 12345")))
    }

    @Test
    fun `a carrier's sender id matches as written or by its middle`() {
        val jio = Person("JE-JIOINF-S")
        assertTrue(ConversationMatch.matches(listOf(jio), Shown(title = "JE-JIOINF-S")))
        assertTrue(ConversationMatch.matches(listOf(jio), Shown(title = "jioinf")))
        assertTrue(ConversationMatch.matches(listOf(jio), Shown(title = "AX-JIOINF-S")))
        assertFalse(ConversationMatch.matches(listOf(jio), Shown(title = "JE-JIOPAY-S")))
    }

    @Test
    fun `someone else's notification is left alone`() {
        assertFalse(ConversationMatch.matches(listOf(riya), Shown(title = "Dev")))
        assertFalse(ConversationMatch.matches(listOf(riya), Shown(title = "+919845011111")))
        // Short codes never count as the same number.
        assertFalse(ConversationMatch.matches(listOf(Person("56161")), Shown(title = "56161702")))
        assertFalse(ConversationMatch.matches(emptyList(), Shown(title = "Riya")))
    }

    @Test
    fun `a notification that bundles another person's messages is not one person's thread`() {
        assertFalse(ConversationMatch.matches(listOf(riya), Shown(title = "Riya", senders = listOf("Riya", "Dev"))))
        assertFalse(ConversationMatch.matches(listOf(riya), Shown(title = "Riya", group = true, senders = listOf("Riya"))))
    }

    @Test
    fun `a contacts lookup address says nothing and is left out`() {
        assertTrue(ConversationMatch.matches(listOf(riya), Shown(title = "Riya", senders = listOf("Riya", "content://com.android.contacts/contacts/lookup/0r1-2"))))
    }

    @Test
    fun `a group thread takes a group notification whose every sender is in it`() {
        val group = listOf(riya, dev)
        assertTrue(ConversationMatch.matches(group, Shown(title = "Riya, Dev", group = true, senders = listOf("Riya", "Dev", "tel:9845011111"))))
        assertFalse(ConversationMatch.matches(group, Shown(title = "Riya, Sam", group = true, senders = listOf("Riya", "Sam"))))
        assertFalse(ConversationMatch.matches(group, Shown(title = "Riya", senders = listOf("Riya"))))
        assertFalse(ConversationMatch.matches(group, Shown(title = "Riya, Dev", group = true)))
    }

    @Test
    fun `a group is known by everyone in it, not by one sender it shares with another group`() {
        val group = listOf(riya, dev)
        // Another group with Riya in it: only Riya wrote, and its title names Sam.
        assertFalse(ConversationMatch.matches(group, Shown(title = "Riya, Sam", group = true, senders = listOf("Riya"))))
        assertFalse(ConversationMatch.matches(group, Shown(title = "Riya", conversationTitle = "Riya, Sam", group = true, senders = listOf("Riya"))))
        // A bigger group with both of them in it.
        assertFalse(ConversationMatch.matches(group, Shown(title = "Riya, Dev & Sam", group = true, senders = listOf("Riya", "Dev"))))
        // A named group where only Riya wrote can't show it is this one: left alone.
        assertFalse(ConversationMatch.matches(group, Shown(title = "Family", group = true, senders = listOf("Riya"))))
        // Dev named in the title, Riya writing: this group.
        assertTrue(ConversationMatch.matches(group, Shown(title = "Riya, Dev", group = true, senders = listOf("Riya"))))
        // A named group where everyone wrote: this group.
        assertTrue(ConversationMatch.matches(group, Shown(title = "Family", group = true, senders = listOf("Riya", "tel:+919845011111"), conversationTitle = "Family"), homeCode = "91"))
    }

    @Test
    fun `numbers keep their country code`() {
        assertFalse(ConversationMatch.sameNumber("+12025550123", "+912025550123"))
        assertFalse(ConversationMatch.sameNumber("+1 202 555 0123", "00912025550123"))
        assertTrue(ConversationMatch.sameNumber("+91 98450 12345", "0091 98450 12345"))
        // Written without a code: the phone's own code is taken.
        assertTrue(ConversationMatch.sameNumber("+919845012345", "09845012345", homeCode = "91"))
        assertFalse(ConversationMatch.sameNumber("+12025550123", "2025550123", homeCode = "91"))
        assertTrue(ConversationMatch.sameNumber("+12025550123", "(202) 555-0123", homeCode = "1"))
        // No home code known: all of the local number after a country code.
        assertTrue(ConversationMatch.sameNumber("+919845012345", "9845012345"))
        assertFalse(ConversationMatch.sameNumber("+12025550123", "5550123"))
        assertFalse(ConversationMatch.matches(listOf(Person("+12025550123")), Shown(title = "+912025550123")))
    }

    @Test
    fun `mark read after a reply only while nothing newer came in`() {
        val answered = ConversationMatch.Heard(newestIncoming = 1_000, posted = 1_000)
        // The app added the reply itself: still only what was answered.
        assertTrue(ConversationMatch.nothingNewer(answered, ConversationMatch.Heard(1_000, 2_000)))
        assertFalse(ConversationMatch.nothingNewer(answered, ConversationMatch.Heard(1_500, 2_000)))
        // Without messages to compare, only an untouched notification.
        assertTrue(ConversationMatch.nothingNewer(ConversationMatch.Heard(null, 1_000), ConversationMatch.Heard(null, 1_000)))
        assertFalse(ConversationMatch.nothingNewer(ConversationMatch.Heard(null, 1_000), ConversationMatch.Heard(null, 1_200)))
        assertFalse(ConversationMatch.nothingNewer(ConversationMatch.Heard(null, 1_000), ConversationMatch.Heard(900, 1_000)))
    }

    @Test
    fun `mark as read is Android's meaning for the button, or its words`() {
        assertTrue(ConversationMatch.marksRead(ConversationMatch.SEMANTIC_MARK_AS_READ, "Gelesen"))
        assertTrue(ConversationMatch.marksRead(0, "Mark as read"))
        assertTrue(ConversationMatch.marksRead(0, " mark read "))
        assertFalse(ConversationMatch.marksRead(0, "Reply"))
        assertFalse(ConversationMatch.marksRead(1, null))
    }

    @Test
    fun `threads with no unread texts left were read`() {
        val before = mapOf(1L to 3, 2L to 1, 3L to 2, 4L to 0, 6L to 2)
        val after = mapOf(1L to 3, 3L to 1, 5L to 4, 6L to 0)
        // Thread 3 only went down (a text deleted): not read.
        assertEquals(listOf(2L, 6L), ConversationMatch.readSince(before, after))
        assertEquals(emptyList<Long>(), ConversationMatch.readSince(emptyMap(), after))
    }
}
