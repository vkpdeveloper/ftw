package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkCalmNotesTest {
    @Test
    fun `a settled note has a rev of when and how big`() {
        assertEquals("1000:42", noteRev(updated = 1_000, size = 42, now = 10_000))
        assertEquals("1000:0", noteRev(updated = 1_000, size = 0, now = 4_000))
    }

    @Test
    fun `a note without a time or size always sends its words`() {
        assertNull(noteRev(updated = 0, size = 42, now = 10_000))
        assertNull(noteRev(updated = 1_000, size = -1, now = 10_000))
    }

    @Test
    fun `a note changed seconds ago always sends its words`() {
        assertNull(noteRev(updated = 9_000, size = 42, now = 10_000))
        assertNull(noteRev(updated = 12_000, size = 42, now = 10_000))
    }
}
