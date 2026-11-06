package com.vkpdeveloper.ftw.ui.compose.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Account row's plan line (C35). */
class PlanNameTest {
    @Test
    fun `plans read as words`() {
        assertEquals("Plus", planName("plus"))
        assertEquals("Pro", planName(" pro "))
        assertEquals("Edu team", planName("edu_team"))
        assertNull(planName(""))
        assertNull(planName(null))
    }
}
