package com.vkpdeveloper.ftw.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiptRulesTest {
    @Test
    fun `grand total beats subtotal and total items`() {
        val text = """
            Cafe Mocha
            Tax Invoice
            GSTIN 29ABCDE1234F1Z5
            Cappuccino 2 x 180 360.00
            Total items 3
            Sub Total 540.00
            CGST 2.5% 13.50
            Total 567.00
            Grand Total 1,067.00
        """.trimIndent()
        val parts = ReceiptRules.read(text)!!
        assertEquals(1067.0, parts.amount, 0.0)
        assertEquals("Cafe Mocha", parts.merchant)
    }

    @Test
    fun `amount on the line after the label`() {
        assertEquals(240.5, ReceiptRules.total(listOf("Amount Payable", "Rs. 240.50")))
    }

    @Test
    fun `no total line, nothing read`() {
        assertNull(ReceiptRules.read("Thank you\nVisit again\n12/10/2026"))
    }
}

class ReceiptRowsTest {
    @Test
    fun `label and price columns become rows again`() {
        val pieces = listOf(
            ReceiptRows.Piece("Cafe Mocha", 40, 60, 100),
            ReceiptRows.Piece("Sub Total", 40, 420, 460),
            ReceiptRows.Piece("Grand Total", 40, 690, 730),
            ReceiptRows.Piece("540.00", 500, 422, 462),
            ReceiptRows.Piece("567.00", 500, 688, 728),
        )
        assertEquals("Cafe Mocha\nSub Total 540.00\nGrand Total 567.00", ReceiptRows.join(pieces))
        assertEquals(567.0, ReceiptRules.read(ReceiptRows.join(pieces))!!.amount, 0.0)
    }
}
