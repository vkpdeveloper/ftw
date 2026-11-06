package com.vkpdeveloper.ftw.wellbeing

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusSentenceTest {
    private fun at(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.NOVEMBER, 7, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private val now = at(14, 46)

    @Test
    fun `till 5 in the afternoon means 5 pm today`() {
        val request = FocusSentence.parse("Focus on my thesis till 5", now)!!
        assertEquals(at(17, 0), request.endsAt)
        assertEquals("my thesis", request.task)
    }

    @Test
    fun `a 24 hour time and am pm both work`() {
        assertEquals(at(17, 30), FocusSentence.parse("deep mode until 17:30", now)!!.endsAt)
        assertEquals(at(16, 0), FocusSentence.parse("focus until 4 pm", now)!!.endsAt)
    }

    @Test
    fun `durations in words and numbers`() {
        assertEquals(now + 25 * 60_000L, FocusSentence.parse("deep mode for 25 minutes", now)!!.endsAt)
        val deck = FocusSentence.parse("focus for 1.5 hours on the deck", now)!!
        assertEquals(now + 90 * 60_000L, deck.endsAt)
        assertEquals("the deck", deck.task)
        assertEquals(now + 60 * 60_000L, FocusSentence.parse("start focus for an hour", now)!!.endsAt)
    }

    @Test
    fun `task alone has no end`() {
        val request = FocusSentence.parse("focus on my thesis", now)!!
        assertNull(request.endsAt)
        assertEquals("my thesis", request.task)
    }

    @Test
    fun `sentences that do not start with a focus word are not focus`() {
        assertNull(FocusSentence.parse("work on the deck until 5", now))
        assertNull(FocusSentence.parse("focusing is hard", now))
    }

    @Test
    fun `more than twelve hours is refused`() {
        assertNull(FocusSentence.parse("focus for 13 hours", now))
    }

    @Test
    fun `label shows the clock and what is left`() {
        assertEquals("5 pm (2 h 14 min)", FocusSentence.untilLabel(at(17, 0), now))
        assertEquals("5:30 pm (44 min)", FocusSentence.untilLabel(at(17, 30), at(16, 46)))
    }
}
