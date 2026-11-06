package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.answer.ClipActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipActionsTest {
    @Test
    fun `a find only counts when it is the clip itself`() {
        assertTrue(ClipActions.covers("+91 98450 12345", "+91 98450 12345"))
        assertTrue(ClipActions.covers("12 MG Road, Bengaluru 560001", "Office: 12 MG Road, Bengaluru 560001"))
        assertFalse(ClipActions.covers("560001", "Office: 12 MG Road, Bengaluru 560001"))
    }

    @Test
    fun `a bare number is a phone only at phone length`() {
        assertTrue(ClipActions.isNumber("91 98450 12345"))
        assertTrue(ClipActions.isNumber("(080) 2345-6789"))
        assertFalse(ClipActions.isNumber("560001"))
        assertFalse(ClipActions.isNumber("Call 98450 12345"))
    }

    @Test
    fun `short clips become tasks, long ones get a summary`() {
        assertEquals(ClipActions.Fallback.TASK, ClipActions.fallback("Renew the car insurance"))
        assertEquals(ClipActions.Fallback.SUMMARISE, ClipActions.fallback("Line one\nLine two"))
        assertEquals(ClipActions.Fallback.SUMMARISE, ClipActions.fallback("word ".repeat(40)))
    }
}
