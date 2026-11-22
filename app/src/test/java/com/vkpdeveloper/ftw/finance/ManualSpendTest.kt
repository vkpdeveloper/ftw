package com.vkpdeveloper.ftw.finance

import org.junit.Assert.assertNotEquals
import org.junit.Test

class ManualSpendTest {
    @Test
    fun `the same typed spend later is a new spend`() {
        val first = SmsTransactionParser.parseManualSpend("spent 250 lunch", 1_000L)!!
        val again = SmsTransactionParser.parseManualSpend("spent 250 lunch", 61_000L)!!

        assertNotEquals(first.sourceHash, again.sourceHash)
        assertNotEquals(first.transactionHash, again.transactionHash)
    }
}
