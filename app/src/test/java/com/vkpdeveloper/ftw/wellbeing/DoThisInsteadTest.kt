package com.vkpdeveloper.ftw.wellbeing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoThisInsteadTest {
    private val apps = listOf(
        DoThisInstead.App("com.amazon.kindle", "Kindle"),
        DoThisInstead.App("com.google.android.gm", "Gmail"),
        DoThisInstead.App("docs", "Docs"),
        DoThisInstead.App("gdocs", "Google Docs"),
    )

    @Test
    fun `a habit left today comes before open tasks`() {
        val pick = DoThisInstead.pick(listOf("Read 10 pages on Kindle"), listOf("Email Priya"), apps)
        assertEquals(Instead("You have \"Read 10 pages on Kindle\" left today.", "com.amazon.kindle", "Kindle", isTask = false), pick)
    }

    @Test
    fun `an open task names its app when the words do`() {
        val pick = DoThisInstead.pick(emptyList(), listOf("Send the Q3 numbers via Gmail", "Call bank"), apps)
        assertEquals("Still open: \"Send the Q3 numbers via Gmail\"", pick?.line)
        assertEquals("com.google.android.gm", pick?.appPackage)
    }

    @Test
    fun `app names match whole words only, longest first`() {
        assertNull(DoThisInstead.appIn("Fix the dockside", apps))
        assertEquals("gdocs", DoThisInstead.appIn("Draft in Google Docs", apps)?.pkg)
    }

    @Test
    fun `nothing to suggest shows nothing`() {
        assertNull(DoThisInstead.pick(emptyList(), emptyList(), apps))
    }
}
