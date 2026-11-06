package com.vkpdeveloper.ftw.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileHintRulesTest {
    private fun to(weekday: Int, minute: Int, ssid: String? = null, from: String = "personal") =
        ManualSwitch(from, "work", weekday, minute, ssid, emptySet())

    @Test
    fun `third switch on the same wifi suggests a wifi rule, once`() {
        val log = listOf(to(1, 600, "Office"), to(2, 620, "Office"))
        val now = to(3, 610, "Office")
        assertNull(ProfileHintRules.suggest(log, now, emptyList(), emptySet(), "Work"))
        val hint = ProfileHintRules.suggest(log + now, now, emptyList(), emptySet(), "Work")!!
        assertEquals(ProfileRule.Wifi("Office"), hint.rule)
        assertEquals("You switched to Work on Office Wi-Fi 3 times.", hint.why)
        assertNull("asked before", ProfileHintRules.suggest(log + now, now, emptyList(), setOf(hint.key), "Work"))
        assertNull("rule exists", ProfileHintRules.suggest(log + now, now, listOf(ProfileRule.Wifi("Office")), emptySet(), "Work"))
    }

    @Test
    fun `same weekday time with switches away gives a time rule`() {
        val away = listOf(
            ManualSwitch("work", "personal", 1, 1080, null, emptySet()),
            ManualSwitch("work", "personal", 2, 1095, null, emptySet()),
        )
        val now = to(3, 555)
        val log = listOf(to(1, 545), to(2, 570)) + away + now
        val hint = ProfileHintRules.suggest(log, now, emptyList(), emptySet(), "Work")!!
        assertEquals(ProfileRule.Time(setOf(1, 2, 3, 4, 5), "09:00", "18:15"), hint.rule)
        assertEquals("You switched to Work around 9 am on 3 weekdays.", hint.why)
    }
}
