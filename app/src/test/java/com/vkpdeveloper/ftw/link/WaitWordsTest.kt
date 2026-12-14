package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitWordsTest {
    private fun holds(want: String, vararg fields: CharSequence?) = WaitWords.holds(fields.toList(), WaitWords.fold(want))

    @Test
    fun `case and accents are ignored, as on the computer`() {
        assertTrue(holds("cafe", "Café ouvert"))
        assertTrue(holds("CAFÉ", "the cafe"))
        assertFalse(holds("cafes", "Café"))
    }

    @Test
    fun `a hint or a view id counts, not only the words shown`() {
        assertTrue(holds("search", null, null, "Search apps", null))
        assertTrue(holds("otp_input", null, null, null, "otp_input"))
        assertFalse(holds("done", null, null, null, null))
    }
}
