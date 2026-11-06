package com.vkpdeveloper.ftw.homeline

import com.vkpdeveloper.ftw.ranker.AppOpen
import com.vkpdeveloper.ftw.ranker.TransitionRecord
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextAppRulesTest {
    private val day = 24 * 3_600_000L

    // Wednesday 4 Nov 2026, 8:30 am.
    private val now = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.NOVEMBER, 4, 8, 30)
    }.timeInMillis

    private fun weekdayMornings(pkg: String, times: Int) = (1..times).map { i ->
        // Same time on earlier weekdays (skip weekends by going back whole weeks).
        AppOpen(pkg, now - (i / 3 + 1) * 7 * day - (i % 3) * day)
    }

    @Test
    fun `time of day hint needs enough history and a clear leader`() {
        val opens = weekdayMornings("news", 7) + weekdayMornings("mail", 3)
        assertEquals("news", NextAppRules.pick(opens, { emptyList() }, now, emptySet()))
        assertNull("already in Essentials", NextAppRules.pick(opens, { emptyList() }, now, setOf("news")))
        assertNull("too few opens", NextAppRules.pick(weekdayMornings("news", 5), { emptyList() }, now, emptySet()))
        val split = weekdayMornings("news", 4) + weekdayMornings("mail", 4) + weekdayMornings("maps", 4)
        assertNull("no clear leader", NextAppRules.pick(split, { emptyList() }, now, emptySet()))
    }

    @Test
    fun `a strong chain right after an app wins`() {
        val opens = listOf(AppOpen("camera", now - 2 * 60_000L))
        val chain = listOf(TransitionRecord("camera", "photos", 8), TransitionRecord("camera", "chat", 2))
        assertEquals("photos", NextAppRules.pick(opens, { chain }, now, emptySet()))
        val stale = listOf(AppOpen("camera", now - 40 * 60_000L))
        assertNull(NextAppRules.pick(stale, { chain }, now, emptySet()))
    }
}
