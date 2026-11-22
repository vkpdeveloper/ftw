package com.vkpdeveloper.ftw.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkPlatformsTest {
    private fun platform(url: String) = LinkPlatforms.forUrl(url)?.name

    @Test
    fun `domains and their subdomains map to a platform`() {
        assertEquals("GitHub", platform("github.com/owner/repo"))
        assertEquals("GitHub", platform("https://gist.github.com/x"))
        assertEquals("YouTube", platform("https://m.youtube.com/watch?v=1"))
        assertEquals("YouTube", platform("youtu.be/abc"))
        assertEquals("X", platform("twitter.com/someone"))
        assertEquals("Wikipedia", platform("en.wikipedia.org/wiki/Kotlin"))
    }

    @Test
    fun `the most specific domain wins`() {
        assertEquals("YouTube Music", platform("music.youtube.com/playlist?list=1"))
        assertEquals("Gmail", platform("mail.google.com/mail/u/0"))
        assertEquals("Google", platform("google.com"))
        assertEquals("Hacker News", platform("news.ycombinator.com"))
    }

    @Test
    fun `one host can serve several products by path`() {
        assertEquals("Google Sheets", platform("docs.google.com/spreadsheets/d/1"))
        assertEquals("Google Slides", platform("docs.google.com/presentation/d/1"))
        assertEquals("Google Docs", platform("docs.google.com/document/d/1"))
        assertEquals("Google Maps", platform("google.com/maps/place/x"))
        assertEquals("Jira", platform("acme.atlassian.net/browse/APP-12"))
        assertEquals("Confluence", platform("acme.atlassian.net/wiki/spaces/X"))
        assertEquals("Atlassian", platform("acme.atlassian.net"))
    }

    @Test
    fun `lookalike hosts and unknown sites have no platform`() {
        assertNull(platform("notgithub.com"))
        assertNull(platform("github.com.evil.io"))
        assertNull(platform("example.com"))
        assertNull(platform("not a url"))
    }

    @Test
    fun `every domain is listed once`() {
        val domains = LinkPlatforms.all.flatMap { it.domains }
        assertEquals(domains.size, domains.toSet().size)
    }
}
