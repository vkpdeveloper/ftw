package com.vkpdeveloper.ftw.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRedactorTest {
    private val token = Regex("\\[([A-Z]+)_[0-9a-f]{4}]")

    private fun kinds(text: String) = token.findAll(text).map { it.groupValues[1] }.toList()

    @Test
    fun `bank sms keeps the amount and date and hides the account and upi id`() {
        val redactor = AiRedactor()
        val out = redactor.redact("Debited Rs 4,500 from a/c XX1234 to ravi@okhdfc on 07-11-26")
        assertEquals(listOf("ACCOUNT", "UPI"), kinds(out))
        assertTrue(out, out.startsWith("Debited Rs 4,500 from a/c [") && out.endsWith(" on 07-11-26"))
        assertEquals(2, redactor.count)
    }

    @Test
    fun `codes, phones, emails and cards are hidden`() {
        val out = AiRedactor().redact("Your OTP is 482913. Call +91 98765 43210 or mail a.b@gmail.com. Card 4111 1111 1111 1111, IFSC HDFC0001234")
        listOf("482913", "98765", "a.b@gmail.com", "4111", "HDFC0001234").forEach { assertFalse(it, it in out) }
        assertEquals(setOf("OTP", "PHONE", "EMAIL", "CARD", "IFSC"), kinds(out).toSet())
    }

    @Test
    fun `a value keeps its placeholder across requests and comes back in the answer`() {
        val first = AiRedactor().redact("a/c XX1234 debited")
        val later = AiRedactor()
        val again = later.redact("XX1234 again")
        assertEquals(token.find(first)!!.value, token.find(again)!!.value)
        assertEquals("From XX1234.", later.restore("From ${token.find(again)!!.value}."))
    }

    @Test
    fun `a placeholder split across streamed pieces is restored whole`() {
        val redactor = AiRedactor()
        val placeholder = token.find(redactor.redact("a/c XX1234"))!!.value
        val restorer = redactor.restorer()
        val pieces = restorer.push("Paid from " + placeholder.take(5)) + restorer.push(placeholder.drop(5) + " today") + restorer.flush()
        assertEquals("Paid from XX1234 today", pieces.joinToString(""))
    }

    @Test
    fun `timestamps and amounts are left alone`() {
        val text = """{"completed_at":1730956800000,"total":130488.5,"date":"2026-11-07"}"""
        assertEquals(text, AiRedactor().redact(text))
    }
}
