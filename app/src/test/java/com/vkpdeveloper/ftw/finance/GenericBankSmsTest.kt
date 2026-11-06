package com.vkpdeveloper.ftw.finance

import com.vkpdeveloper.ftw.finance.insights.AiTxnReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenericBankSmsTest {
    @Test
    fun `reads debits from banks without their own parser`() {
        val sbi = GenericBankSms.parse("Dear UPI user A/C X4321 debited by Rs 250.00 on 07Nov26 trf to SWIGGY Refno 431234567890. -SBI")!!
        assertEquals(250.0, sbi.amount, 0.0)
        assertEquals("SBI", sbi.bank)
        assertEquals("4321", sbi.accountLast4)
        assertEquals("Swiggy", sbi.merchant)
        assertEquals("431234567890", sbi.reference)

        val icici = GenericBankSms.parse("ICICI Bank Acct XX123 debited for Rs 1,299.00 on 07-Nov-26; netflix.upi@icici credited. UPI:431299")!!
        assertEquals(1_299.0, icici.amount, 0.0)
        assertEquals("123", icici.accountLast4)
        assertEquals("Netflix", icici.merchant)

        val card = GenericBankSms.parse("Spent INR 640 on your Kotak Card ending 9876 at PAYTM*NOIDA4521 on 07/11/2026.")!!
        assertEquals("Paytm", card.merchant)
        assertEquals("KOTAK", card.bank)
    }

    @Test
    fun `credits, codes, bills and requests are not spends`() {
        listOf(
            "Rs 5,000 credited to your A/c XX1234 by NEFT. Avl bal Rs 9,000 -HDFC",
            "123456 is your OTP for a txn of Rs 2,000 at Amazon. Do not share.",
            "Your credit card bill of Rs 12,000 is due on 15 Nov.",
            "Rs 499 will be debited on 10 Nov for your Netflix mandate.",
            "PhonePe: Ana has requested Rs 300 from you.",
        ).forEach { assertNull(it, GenericBankSms.parse(it)) }
    }

    @Test
    fun `merchant names come out clean`() {
        assertEquals("Amazon Pay", MerchantNames.clean("AMAZON PAY INDIA PVT LTD"))
        assertEquals("Swiggy", MerchantNames.clean("swiggy.food@axisbank"))
        assertEquals("Sharma General Store", MerchantNames.clean("SHARMA GENERAL STORE 1234"))
    }

    @Test
    fun `model answers are kept only when the message backs them`() {
        val body = "A/c *5566 Dr with INR 1,250.50 on 07-11 towards ACME FOODS. Bal INR 3,000.00"
        val ok = AiTxnReader.validate("""{"direction":"debit","amount":1250.5,"merchant":"ACME FOODS","account_tail":"5566","bank":"Union"}""", body)!!
        assertEquals(1_250.5, ok.amount, 0.0)
        assertEquals("5566", ok.accountLast4)
        assertEquals("Acme Foods", ok.merchant)
        assertNull("amount not in the text", AiTxnReader.validate("""{"direction":"debit","amount":1520}""", body))
        assertNull("not a debit", AiTxnReader.validate("""{"direction":"credit","amount":1250.5}""", body))
        assertNull("not json", AiTxnReader.validate("I think it is 1250.5", body))
        assertEquals("", AiTxnReader.validate("""{"direction":"debit","amount":1250.5,"account_tail":"9999"}""", body)!!.accountLast4)
        assertTrue(AiTxnReader.looksLikeMoney(body))
    }
}
