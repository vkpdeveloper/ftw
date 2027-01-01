package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CurrencyHelperTest {
    @Test
    fun `a symbol on either side converts like the code written out`() {
        for ((typed, written) in listOf(
            "$100 to inr" to "100 usd to inr",
            "100₹ to usd" to "100 inr to usd",
            "€1.5k to gbp" to "1.5k eur to gbp",
            "৳1,000 in eur" to "1000 bdt in eur",
        )) {
            val expected = CurrencyHelper.parseAndConvert(written)
            assertNotNull(written, expected)
            assertEquals(typed, expected, CurrencyHelper.parseAndConvert(typed))
        }
    }
}
