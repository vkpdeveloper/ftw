package com.vkpdeveloper.ftw.wellbeing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatForRulesTest {
    private val ig = "com.instagram.android"

    @Test
    fun `asks only for picked apps, and not again right after an answer`() {
        assertFalse(WhatForRules.needsAsk("com.other", listOf(ig), null, now = 0))
        assertTrue(WhatForRules.needsAsk(ig, listOf(ig), null, now = 0))
        assertFalse(WhatForRules.needsAsk(ig, listOf(ig), lastAnsweredAt = 1_000, now = 1_000 + WhatForRules.PASS_MS - 1))
        assertTrue(WhatForRules.needsAsk(ig, listOf(ig), lastAnsweredAt = 1_000, now = 1_000 + WhatForRules.PASS_MS))
    }

    @Test
    fun `a clock that went back asks again`() {
        assertTrue(WhatForRules.needsAsk(ig, listOf(ig), lastAnsweredAt = 10_000, now = 5_000))
    }

    @Test
    fun `recent reasons are the newest distinct ones for that app, without just browsing`() {
        val log = listOf(
            Intention(ig, "reply to Sam", 1),
            Intention(ig, "", 2),
            Intention("com.other", "news", 3),
            Intention(ig, "Reply to Sam ", 4),
            Intention(ig, "post photos", 5),
            Intention(ig, "check story", 6),
            Intention(ig, "find cafe", 7),
        )

        assertEquals(listOf("find cafe", "check story", "post photos"), WhatForRules.recentReasons(log, ig))
        assertEquals(listOf("find cafe", "check story", "post photos", "Reply to Sam"), WhatForRules.recentReasons(log, ig, limit = 5))
    }

    @Test
    fun `still on purpose names the stated reason when there is one`() {
        assertEquals("20 min on Instagram. Still on purpose?", PurposeRules.stillOnPurposeText(20, "Instagram", null))
        assertEquals("30 min on Instagram. Still on \"reply to Sam\"?", PurposeRules.stillOnPurposeText(30, "Instagram", "reply to Sam"))
    }
}
