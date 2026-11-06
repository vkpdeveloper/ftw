package com.vkpdeveloper.ftw.calls

import com.vkpdeveloper.ftw.homeline.LiveNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallerCluesTest {
    private val now = 1_762_500_000_000L
    private val hour = 3_600_000L

    @Test
    fun `a number named in a recent text from a sender`() {
        val texts = listOf(TextMessage("VM-DLVERY-S", "Out for delivery. Agent Ravi 98765 43210 will call.", now - 2 * hour))
        assertEquals(
            "In a text from DLVERY today: Out for delivery. Agent Ravi 98765 43210 will call.",
            CallerClues.line("+919876543210", texts, emptyList(), now) { it },
        )
    }

    @Test
    fun `a live notification wins over texts`() {
        val live = LiveNote("k", "in.swiggy.android", "Order on the way", "Call Sunil at 9876543210", now - hour, true, null)
        val texts = listOf(TextMessage("+919876543210", "hi", now - hour))
        assertEquals(
            "In a Swiggy notification: Call Sunil at 9876543210",
            CallerClues.line("9876543210", texts, listOf(live), now) { "Swiggy" },
        )
    }

    @Test
    fun `no clue, no line`() {
        assertNull(CallerClues.line("9876543210", listOf(TextMessage("AX-BANK", "OTP 123456", now)), emptyList(), now) { it })
        assertNull(CallerClues.line("12345", emptyList(), emptyList(), now) { it })
    }
}
