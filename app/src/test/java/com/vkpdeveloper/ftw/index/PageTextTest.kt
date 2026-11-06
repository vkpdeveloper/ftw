package com.vkpdeveloper.ftw.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTextTest {
    @Test
    fun `reads title, description and body text without scripts`() {
        val html = """
            <html><head><title>Sleep &amp; memory</title>
            <meta property="og:description" content="Why naps help you learn">
            <script>var x = "noise";</script><style>.a{}</style></head>
            <body><nav>Menu</nav><p>Short naps  help memory.</p></body></html>
        """.trimIndent()
        val page = PageText.read(html)
        assertEquals("Sleep & memory", page.title)
        assertEquals("Why naps help you learn", page.description)
        assertTrue(page.text, "Short naps help memory." in page.text)
        assertFalse("noise" in page.text || "Menu" in page.text)
    }
}
