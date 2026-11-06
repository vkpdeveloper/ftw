package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepRulesTest {
    private val usual = listOf(420, 430, 410, 440, 425, 415)

    @Test
    fun `a usual night says nothing`() {
        assertNull(SleepRules.line(400, usual))
        assertNull(SleepRules.line(null, usual))
    }

    @Test
    fun `far from the usual says how far`() {
        assertEquals("Slept 5 h 10 min, 1 h 45 min less than usual", SleepRules.line(310, usual))
        assertEquals("Slept 9 h, 1 h 45 min more than usual", SleepRules.line(540, usual))
    }

    @Test
    fun `without history only a short night is said`() {
        assertEquals("Slept 4 h 20 min last night", SleepRules.line(260, listOf(420)))
        assertNull(SleepRules.line(420, listOf(420)))
    }
}
