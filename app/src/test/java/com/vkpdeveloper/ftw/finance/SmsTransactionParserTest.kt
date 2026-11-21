package com.vkpdeveloper.ftw.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Bank texts as banks send them. A missed spend never pops up and leaves no
 * row, so every format a phone in India commonly gets is pinned here.
 */
class SmsTransactionParserTest {

    private fun spend(text: String): PendingMoneyTransaction {
        val parsed = SmsTransactionParser.parse(text, 1_000L)
        assertNotNull("not read as a spend: $text", parsed)
        return parsed!!
    }

    private fun assertSpend(text: String, amount: Double, shop: String, bank: String, last4: String, rail: String) {
        val parsed = spend(text)
        assertEquals("amount of: $text", amount, parsed.amount, 0.001)
        assertEquals("shop of: $text", shop, parsed.merchant)
        assertEquals("bank of: $text", bank, parsed.bankName)
        assertEquals("account of: $text", last4, parsed.accountLast4)
        assertEquals("rail of: $text", rail, parsed.paymentRail)
    }

    @Test
    fun `hdfc credit card spends`() {
        assertSpend(
            "Spent Rs.1,250.00 On HDFC Bank Card 1234 At SWIGGY On 2026-11-10:14:23:45.Not You? To Block+Reissue Call 18002586161/SMS BLOCK CC 1234 to 7308080808",
            1250.0, "Swiggy", "HDFC", "1234", "CARD",
        )
        assertSpend(
            "Rs.499.00 spent on HDFC Bank Card xx1234 at AMAZON PAY INDIA on 2026-11-10:09:05:11. Avl Lmt:Rs.98,501.00. Not you? Call 18002586161",
            499.0, "Amazon Pay India", "HDFC", "1234", "CARD",
        )
    }

    @Test
    fun `hdfc debit card spend`() {
        assertSpend(
            "Thank you for using your HDFC Bank Debit Card ending 4821 for Rs 500.00 at BIGBASKET on 10-11-2026 14:23:45. Not you? Call 18002586161",
            500.0, "Bigbasket", "HDFC", "4821", "CARD",
        )
    }

    @Test
    fun `icici card spends`() {
        assertSpend(
            "INR 1,250.00 spent using ICICI Bank Card XX9001 on 10-Nov-26 on SWIGGY. Avl Limit: INR 98,750.00. If not you, call 1800 2662/SMS BLOCK 9001 to 9215676766.",
            1250.0, "Swiggy", "ICICI", "9001", "CARD",
        )
        assertSpend(
            "Your ICICI Bank Debit Card XX9001 has been used for INR 320.00 at Blue Tokai Coffee on 10-Nov-26. Avl Bal: INR 12,000.00.",
            320.0, "Blue Tokai Coffee", "ICICI", "9001", "CARD",
        )
    }

    @Test
    fun `icici account upi payment names the shop that was credited`() {
        assertSpend(
            "ICICI Bank Acct XX123 debited for Rs 250.00 on 10-Nov-26; ZOMATO credited. UPI:431234567890. Call 18002662 for dispute. SMS BLOCK 123 to 9215676766.",
            250.0, "Zomato", "ICICI", "123", "UPI",
        )
    }

    @Test
    fun `sbi card and upi`() {
        assertSpend(
            "Rs.1,250.00 spent on your SBI Credit Card ending 5566 at UBER INDIA on 10/11/26. Trxn. not done by you? Report at https://sbicard.com/Dispute",
            1250.0, "Uber India", "SBI", "5566", "CARD",
        )
        assertSpend(
            "Dear UPI user A/C X7788 debited by 250.0 on date 10Nov26 trf to SWIGGY Refno 431234567890. If not u? call 1800111109. -SBI",
            250.0, "Swiggy", "SBI", "7788", "UPI",
        )
    }

    @Test
    fun `kotak upi takes the shop from the handle`() {
        assertSpend(
            "Sent Rs.250.00 from Kotak Bank AC X1234 to swiggy@icici on 10-11-26.UPI Ref 431234567890. Not you, https://kotak.com/KBANKT/Fraud",
            250.0, "Swiggy", "KOTAK", "1234", "UPI",
        )
    }

    @Test
    fun `axis debit at a shop keeps the shop name`() {
        assertSpend(
            "INR 250.00 debited\nA/c no. XX4821\n11-11-26, 14:23:45\nat SWIGGY\nNot you? SMS BLOCKCARD 4821 to 919951860002 - Axis Bank",
            250.0, "Swiggy", "AXIS", "4821", "",
        )
    }

    @Test
    fun `axis card spend with the shop on its own line`() {
        assertSpend(
            "Spent INR 1,250.00\nAxis Bank Card no. XX4821\n10-11-26 14:23:45 IST\nSWIGGY\nAvl Limit: INR 98,750.00\nNot you? SMS BLOCK 4821 to 919951860002",
            1250.0, "Swiggy", "AXIS", "4821", "CARD",
        )
    }

    @Test
    fun `formats read before still read the same`() {
        assertSpend(
            "INR 250.00 debited\nA/c no. XX4821\n11-11-26, 14:23:45\nUPI/P2M/431234567890/SWIGGY\nNot you? SMS BLOCKUPI Cust ID to 919951860002 - Axis Bank",
            250.0, "SWIGGY", "AXIS", "4821", "UPI",
        )
        assertSpend(
            "Sent Rs.180.00\nFrom HDFC Bank A/C *1234\nTo UBER INDIA SYSTEMS\nOn 11/11/26\nRef 431234567890\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
            180.0, "UBER INDIA SYSTEMS", "HDFC", "1234", "UPI",
        )
    }

    @Test
    fun `two card spends of one amount on one day stay apart`() {
        val first = spend("Spent Rs.120.00 On HDFC Bank Card 1234 At CHAAYOS On 2026-11-10:09:00:01.Not You? Call 18002586161")
        val second = spend("Spent Rs.120.00 On HDFC Bank Card 1234 At CHAAYOS On 2026-11-10:17:42:10.Not You? Call 18002586161")
        assert(first.transactionHash != second.transactionHash)
    }

    @Test
    fun `texts that are not spends are ignored`() {
        val notSpends = listOf(
            "123456 is your OTP for a transaction of Rs.1,250.00 at SWIGGY on HDFC Bank Card 1234. Do not share it with anyone.",
            "Rs.5,000.00 credited to your A/c XX1234 on 10-11-26 by NEFT. Avl Bal Rs.20,000.00 - HDFC Bank",
            "Payment of Rs 5,000.00 received on your ICICI Bank Credit Card XX9001. Thank you.",
            "Your HDFC Bank Credit Card 1234 statement is ready. Total amount due Rs.12,345.00, min amt due Rs.620.00, is due on 25-11-26.",
            "Transaction of INR 999.00 at NETFLIX on ICICI Bank Card XX9001 was declined due to insufficient limit.",
            "Refund of Rs.250.00 from SWIGGY credited to your A/c XX1234 - Axis Bank",
            "Rs.499 will be debited from your HDFC Bank A/c 1234 on 15-11-26 towards NETFLIX mandate.",
        )
        notSpends.forEach { assertNull(it, SmsTransactionParser.parse(it, 1_000L)) }
    }
}
