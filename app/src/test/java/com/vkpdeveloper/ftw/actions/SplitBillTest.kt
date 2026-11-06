package com.vkpdeveloper.ftw.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SplitBillTest {
    @Test
    fun `names and amount, with the user counted in`() {
        val split = SplitBill.parse("split ₹2,400 with rahul, ana and me")!!
        assertEquals(2400.0, split.total, 0.0)
        assertEquals(listOf("Rahul", "Ana"), split.names)
        assertEquals(800.0, split.share, 0.0)
    }

    @Test
    fun `uneven shares round to paise`() {
        assertEquals(333.33, SplitBill.parse("split 1000 a b")!!.share, 0.0)
    }

    @Test
    fun `not a split`() {
        assertNull(SplitBill.parse("split screen"))
        assertNull(SplitBill.parse("split 2400"))
        assertNull(SplitBill.parse("splitwise"))
    }
}
