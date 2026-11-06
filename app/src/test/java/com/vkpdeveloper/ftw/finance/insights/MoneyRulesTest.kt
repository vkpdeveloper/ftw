package com.vkpdeveloper.ftw.finance.insights

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyRulesTest {
    private val day = 24 * 60 * 60_000L

    private fun at(year: Int, month: Int, dayOfMonth: Int, hour: Int = 10): Long = Calendar.getInstance().apply {
        clear()
        set(year, month, dayOfMonth, hour, 0)
    }.timeInMillis

    @Test
    fun `month pace speaks only when the month is heading over plan`() {
        // 30k in 10 days of a 30 day month heads to 90k against 60k.
        val pace = MonthPaceRule.pace(30_000.0, 60_000.0, dayOfMonth = 10, daysInMonth = 30)!!
        assertEquals(90_000.0, pace.projected, 0.01)
        assertEquals(30_000.0, pace.over, 0.01)
        assertNull(MonthPaceRule.pace(18_000.0, 60_000.0, 10, 30))
        assertNull("too early to judge", MonthPaceRule.pace(30_000.0, 60_000.0, 3, 30))
    }

    @Test
    fun `fixed payments are left out of the pace`() {
        val rent = Debit("Landlord", "Rent", 25_000.0, 0)
        assertTrue(MonthPaceRule.isFixed(rent, emptyList(), listOf(25_000.0)))
        assertTrue(MonthPaceRule.isFixed(Debit("NETFLIX COM", "Fun", 649.0, 0), listOf("Netflix"), emptyList()))
        assertTrue(!MonthPaceRule.isFixed(Debit("Swiggy", "Food", 420.0, 0), listOf("Netflix"), listOf(649.0)))
    }

    @Test
    fun `unusual spend needs history, a big ratio and a real amount`() {
        val usual = List(8) { mapOf("Food" to 2_000.0, "Travel" to 500.0) }
        val outlier = UnusualSpend.find(mapOf("Food" to 4_200.0, "Travel" to 900.0), usual)!!
        assertEquals("Food", outlier.category)
        assertEquals("2x", UnusualSpend.timesLabel(outlier.times))
        // Travel is 1.8x but only 400 more: not worth a line.
        assertNull(UnusualSpend.find(mapOf("Travel" to 900.0), usual))
        assertNull("not enough weeks", UnusualSpend.find(mapOf("Food" to 9_000.0), usual.take(3)))
    }

    @Test
    fun `subscription finder wants a monthly rhythm and a similar amount`() {
        val now = at(2026, Calendar.NOVEMBER, 7)
        val debits = listOf(
            Debit("NETFLIX.COM 1234", "Fun", 649.0, now - 65 * day),
            Debit("NETFLIX COM", "Fun", 649.0, now - 35 * day),
            Debit("Netflix.com", "Fun", 649.0, now - 5 * day),
            Debit("Swiggy", "Food", 320.0, now - 40 * day),
            Debit("Swiggy", "Food", 910.0, now - 10 * day),
            Debit("Gym", "Health", 1_500.0, now - 100 * day),
            Debit("Gym", "Health", 1_500.0, now - 70 * day),
        )
        val found = SubscriptionFinder.find(debits, tracked = emptyList(), dismissed = emptyList(), now = now)
        assertEquals(listOf("netflix"), found.map { it.key })
        assertEquals("com.netflix.mediaclient", found.single().packageName)
        assertTrue(SubscriptionFinder.find(debits, listOf("Netflix"), emptyList(), now).isEmpty())
        assertTrue(SubscriptionFinder.find(debits, emptyList(), listOf("netflix"), now).isEmpty())
    }

    @Test
    fun `bill sms gives the kind, amount and due date`() {
        val received = at(2026, Calendar.NOVEMBER, 7)
        val card = BillSms.parse(
            "Your HDFC Bank Credit Card XX1234 statement: Total due Rs.12,345.67, Min due Rs.620. Due date 15-Nov-26.",
            received,
        )!!
        assertEquals("Card bill", card.name)
        assertEquals(12_345.67, card.amount!!, 0.001)
        assertEquals(at(2026, Calendar.NOVEMBER, 15, 0), card.dueAt)

        val power = BillSms.parse("Electricity bill of INR 1,840 for your account is due by 12/11/2026. Pay now.", received)!!
        assertEquals("Electricity bill", power.name)
        assertEquals(at(2026, Calendar.NOVEMBER, 12, 0), power.dueAt)

        assertNull(BillSms.parse("Thank you for your payment of Rs 12,345.67 towards your credit card.", received))
        assertEquals("Insurance", BillSms.kind("Your premium of Rs 2,000 is due on 20 Nov"))
    }

    @Test
    fun `a later payment message clears the bill`() {
        val received = at(2026, Calendar.NOVEMBER, 3)
        val bill = "Credit card bill Rs 5,000 due on 10 Nov 2026" to received
        val paid = "Payment of Rs 5,000 received for your credit card. Thank you." to received + day
        assertEquals(1, BillSms.open(listOf(bill), received).size)
        assertTrue(BillSms.open(listOf(bill, paid), received + day).isEmpty())
    }

    @Test
    fun `due labels read like people talk`() {
        val now = at(2026, Calendar.NOVEMBER, 7) // a Saturday
        assertEquals("today", BillSms.dueLabel(now, now))
        assertEquals("tomorrow", BillSms.dueLabel(now + day, now))
        assertEquals("Tue", BillSms.dueLabel(now + 3 * day, now))
        assertNotNull(BillSms.dueLabel(now + 10 * day, now))
    }
}
