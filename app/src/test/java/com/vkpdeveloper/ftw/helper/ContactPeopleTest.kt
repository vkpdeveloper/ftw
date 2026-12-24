package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.helper.ContactsHelper.PhoneRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** One person per name, each number once, and the number most likely meant. */
class ContactPeopleTest {
    @Test
    fun `several numbers belong to one person, and the only mobile is meant`() {
        val mom = people(row(1, "Mom", mobile("98765 43210")), row(1, "Mom", work("011 2345 6789"))).single()
        assertEquals(listOf("98765 43210", "011 2345 6789"), mom.lines.map { it.number })
        assertEquals("98765 43210", mom.likelyLine?.number)
    }

    @Test
    fun `the default number wins over the mobile`() {
        val mom = people(row(1, "Mom", mobile("98765 43210")), row(1, "Mom", work("011 2345 6789").copy(default = true))).single()
        assertEquals("011 2345 6789", mom.likelyLine?.number)
    }

    @Test
    fun `two mobiles and no default is a question`() {
        assertNull(people(row(1, "Mom", mobile("98765 43210")), row(1, "Mom", mobile("91234 56789"))).single().likelyLine)
    }

    @Test
    fun `one number written several ways is one number, and keeps being the default`() {
        val mom = people(
            row(1, "Mom", mobile("98765 43210")),
            row(1, "Mom", mobile("+91 98765-43210").copy(default = true)),
            row(1, "Mom", mobile("09876543210")),
        ).single()
        assertEquals(listOf(mobile("+91 98765-43210").copy(default = true)), mom.lines)
    }

    @Test
    fun `short numbers are only the same when every digit is`() {
        assertEquals(2, people(row(1, "Bank", work("1800")), row(1, "Bank", work("91800"))).single().lines.size)
    }

    @Test
    fun `numbers that differ in the area code are two numbers`() {
        assertEquals(2, numbers("+12025550131", "+1 302-555-0131"))
        assertEquals(2, numbers("0012025550131", "0013025550131"))
        assertEquals(2, numbers("+12025550131", "001 302 555 0131"))
        assertEquals(2, numbers("011 1 202 555 0131", "011 1 302 555 0131"))
        assertEquals(2, numbers("(202) 555-0131", "(302) 555-0131"))
        assertEquals(2, numbers("+13025550131", "(202) 555-0131"))
        assertEquals(2, numbers("+13025550131", "1 (202) 555-0131"))
    }

    @Test
    fun `a number with and without its country code is one number`() {
        assertEquals(1, numbers("+12025550131", "+1 202-555-0131"))
        assertEquals(1, numbers("+12025550131", "001 202 555 0131"))
        assertEquals(1, numbers("+12025550131", "1 (202) 555-0131"))
        assertEquals(1, numbers("+12025550131", "(202) 555-0131"))
        assertEquals(1, numbers("0091 98765 43210", "098765 43210"))
        assertEquals(1, numbers("+91 11 2345 6789", "011 2345 6789"))
        assertEquals(1, numbers("+33 6 12 34 56 78", "06 12 34 56 78"))
    }

    @Test
    fun `Android's own full number decides when it has one`() {
        fun lines(vararg saved: Pair<String, String>) =
            people(*saved.map { (number, full) -> row(1, "Mom", mobile(number).copy(full = full)) }.toTypedArray()).single().lines.size
        assertEquals(2, lines("+1 302 555 0131" to "+13025550131", "(202) 555-0131" to "+12025550131"))
        assertEquals(1, lines("+1 202 555 0131" to "+12025550131", "(202) 555-0131" to "+12025550131"))
        // The full number leaves out the extension.
        assertEquals(2, lines("(202) 555-0131 ext. 12" to "+12025550131", "(202) 555-0131 ext. 34" to "+12025550131"))
        assertEquals(2, lines("(202) 555-0131 ext. 0131" to "+12025550131", "(202) 555-0131" to "+12025550131"))
        assertEquals(1, lines("(202) 555-0131 ext. 12" to "+12025550131", "+1 202-555-0131 ext. 12" to "+12025550131"))
    }

    @Test
    fun `a number the assistant can't dial never hides the plain one`() {
        assertEquals(2, numbers("(202) 555-0131#", "(202) 555-0131"))
        assertEquals(2, numbers("(202) 555-0131,", "(202) 555-0131"))
    }

    @Test
    fun `a SIM copy of a contact is the same person`() {
        val mom = people(
            row(1, "Mom", mobile("98765 43210")),
            row(1, "Mom", work("011 2345 6789")),
            row(2, "mom", mobile("+919876543210")),
        ).single()
        assertEquals(2, mom.lines.size)
        assertEquals("98765 43210", mom.likelyLine?.number)
    }

    @Test
    fun `two people with one name stay two people`() {
        val rahuls = people(row(1, "Rahul", mobile("98765 43210")), row(2, "Rahul", work("91234 56789")))
        assertEquals(listOf("98765 43210", "91234 56789"), rahuls.map { it.lines.single().number })
    }

    @Test
    fun `a SIM drops the emoji, and it is still one person`() {
        val mom = people(row(1, "Mom", mobile("9876543210")), row(2, "Mom \u2764\uFE0F", mobile("+91 98765 43210")), row(2, "Mom \u2764\uFE0F", work("011 2345 6789"))).single()
        assertEquals("Mom \u2764\uFE0F", mom.name)
        assertEquals(2, mom.lines.size)
    }

    @Test
    fun `a contact that has both numbers joins the two it was copied to`() {
        val rows = arrayOf(row(1, "Mom", mobile("98765 43210")), row(2, "Mom", work("011 2345 6789")), row(3, "Mom", mobile("98765 43210")), row(3, "Mom", work("011 2345 6789")))
        assertEquals(2, people(*rows).single().lines.size)
    }

    @Test
    fun `people who share a landline stay two people`() {
        assertEquals(listOf("Mom", "Dad"), people(row(1, "Mom", work("011 2345 6789")), row(2, "Dad", work("011 2345 6789"))).map { it.name })
    }

    /** How many numbers are left of what one contact was saved with. */
    private fun numbers(vararg saved: String) = people(*saved.map { row(1, "Mom", mobile(it)) }.toTypedArray()).single().lines.size

    private fun people(vararg rows: PhoneRow) = ContactsHelper.group(rows.toList())

    private fun row(contact: Long, name: String, line: PhoneLine) = PhoneRow(contact, name, line)

    private fun mobile(number: String) = PhoneLine(number, "mobile", mobile = true)

    private fun work(number: String) = PhoneLine(number, "work")
}
