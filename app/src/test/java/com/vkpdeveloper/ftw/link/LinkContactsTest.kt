package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkContacts.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkContactsTest {
    private fun row(id: Long, name: String?, number: String?, starred: Boolean = false, times: Int = 0, last: Long = 0) =
        Row(id, name, number, starred, times, last)

    @Test
    fun `one contact per id with each number once, sorted by name`() {
        val contacts = LinkContacts.group(
            sequenceOf(
                row(2, "zoe", "+91 98450 12345"),
                row(1, "Aabha", "+919845012345", starred = true, times = 4, last = 1_700_000_000_000),
                row(2, "zoe", "+91-98450-12345"),
                row(2, "zoe", "080 2222 3333"),
                row(1, "Aabha", "+91 98450 12345"),
            ),
        )
        assertEquals(listOf("Aabha", "zoe"), contacts.map { it.name })
        assertEquals(listOf("+919845012345"), contacts[0].numbers)
        assertEquals(listOf("+91 98450 12345", "080 2222 3333"), contacts[1].numbers)
        assertTrue(contacts[0].starred)
        assertEquals(4, contacts[0].timesContacted)
        assertEquals(1_700_000_000_000, contacts[0].lastContacted)
    }

    @Test
    fun `rows without a number are left out and a nameless contact goes by its number`() {
        val contacts = LinkContacts.group(sequenceOf(row(1, "Nobody", null), row(2, "Blank", "  "), row(3, null, "12345"), row(4, " ", "678")))
        assertEquals(listOf("12345", "678"), contacts.map { it.name })
    }

    @Test
    fun `the list stops at the cap`() {
        val contacts = LinkContacts.group((1L..5L).asSequence().map { row(it, "C$it", "$it$it$it") }, max = 3)
        assertEquals(listOf("C1", "C2", "C3"), contacts.map { it.name })
    }

    @Test
    fun `the json leaves out what Android no longer keeps`() {
        val plain = LinkContacts.group(sequenceOf(row(7, "Sam", "555"))).single().json()
        assertEquals("7", plain.getString("id"))
        assertEquals("Sam", plain.getString("name"))
        assertEquals("555", plain.getJSONArray("numbers").getString(0))
        assertFalse(plain.getBoolean("starred"))
        assertFalse(plain.has("timesContacted"))
        assertFalse(plain.has("lastContacted"))
        val used = LinkContacts.group(sequenceOf(row(7, "Sam", "555", starred = true, times = 2, last = 9))).single().json()
        assertEquals(2, used.getInt("timesContacted"))
        assertEquals(9L, used.getLong("lastContacted"))
    }

    @Test
    fun `the revision ignores order and changes with any contact`() {
        val base = listOf(1L to 100L, 2L to 200L, 3L to 300L)
        val rev = LinkContacts.revision(base.asSequence())
        assertEquals(rev, LinkContacts.revision(base.reversed().asSequence()))
        assertNotEquals(rev, LinkContacts.revision((base + (4L to 50L)).asSequence()))
        assertNotEquals(rev, LinkContacts.revision(base.drop(1).asSequence()))
        assertNotEquals(rev, LinkContacts.revision(listOf(1L to 100L, 2L to 201L, 3L to 300L).asSequence()))
        // One contact swapped for another, the newest change and the count unchanged.
        assertNotEquals(rev, LinkContacts.revision(listOf(1L to 100L, 5L to 200L, 3L to 300L).asSequence()))
        // An edit to an older contact keeps the newest time but still shows.
        assertNotEquals(rev, LinkContacts.revision(listOf(1L to 150L, 2L to 200L, 3L to 300L).asSequence()))
        assertEquals("1-0-0-0", LinkContacts.revision(emptySequence()))
    }
}
