package com.vkpdeveloper.ftw.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkUrlsTest {
    @Test
    fun `recognises typed and pasted links`() {
        listOf(
            "github.com",
            "www.youtube.com/watch?v=abc",
            "https://Docs.Google.com/spreadsheets/d/1",
            "http://example.co.uk:8080/a#b",
            "  news.ycombinator.com  ",
        ).forEach { assertTrue(it, LinkUrls.isUrl(it)) }
    }

    @Test
    fun `numbers, abbreviations and sentences are not links`() {
        listOf("1.5", "e.g", "github", "open github.com", "ftp://example.com", "").forEach {
            assertFalse(it, LinkUrls.isUrl(it))
        }
    }

    @Test
    fun `normalise adds https and lowercases only scheme and host`() {
        assertEquals("https://github.com/Owner/Repo", LinkUrls.normalize(" GitHub.com/Owner/Repo "))
        assertEquals("http://example.com", LinkUrls.normalize("HTTP://Example.com/"))
        assertEquals("https://example.com/?q=A", LinkUrls.normalize("example.com/?q=A"))
    }

    @Test
    fun `host drops www and path drops query`() {
        assertEquals("youtube.com", LinkUrls.host("https://www.youtube.com/watch?v=1"))
        assertEquals("/watch", LinkUrls.path("https://www.youtube.com/watch?v=1"))
        assertEquals("", LinkUrls.path("youtube.com/"))
        assertEquals(listOf("owner", "repo"), LinkUrls.pathSegments("github.com/owner/repo/"))
    }

    @Test
    fun `same link ignores scheme default, case of host and trailing slash`() {
        assertTrue(LinkUrls.same("github.com/a/b/", "https://GITHUB.com/a/b"))
        assertFalse(LinkUrls.same("github.com/a/b", "github.com/a/c"))
    }
}
