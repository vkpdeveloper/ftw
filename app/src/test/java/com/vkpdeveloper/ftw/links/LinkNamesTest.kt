package com.vkpdeveloper.ftw.links

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkNamesTest {
    @Test
    fun `known platforms name links from the path`() {
        assertEquals("ftw", LinkNames.detect("github.com/vkpdeveloper/ftw", "GitHub - vkpdeveloper/ftw: A launcher"))
        assertEquals("vkpdeveloper", LinkNames.detect("github.com/vkpdeveloper", null))
        assertEquals("r/androiddev", LinkNames.detect("reddit.com/r/androiddev/top", "Top posts"))
        assertEquals("@someone", LinkNames.detect("x.com/someone", null))
        assertEquals("@mkbhd", LinkNames.detect("youtube.com/@mkbhd", null))
    }

    @Test
    fun `platform pages that aren't owners fall back to the title`() {
        assertEquals("Trending", LinkNames.detect("github.com/trending", "Trending · GitHub"))
        assertEquals("Explore", LinkNames.detect("instagram.com/explore", "Explore • Instagram"))
    }

    @Test
    fun `page titles lose the site name`() {
        assertEquals("Never Gonna Give You Up", LinkNames.detect("youtube.com/watch?v=dQw4", "Never Gonna Give You Up - YouTube"))
        assertEquals("Kotlin (programming language)", LinkNames.detect("en.wikipedia.org/wiki/Kotlin", "Kotlin (programming language) - Wikipedia"))
        assertEquals("Release notes", LinkNames.detect("blog.example.com/notes", "Example | Release notes"))
    }

    @Test
    fun `a home page keeps the site's own name`() {
        assertEquals("The Verge", LinkNames.detect("theverge.com", "The Verge | Tech news and reviews"))
    }

    @Test
    fun `entities are decoded and long titles cut at a word`() {
        assertEquals("Tom & Jerry's", LinkNames.detect("example.com/tj", "Tom &amp; Jerry&#39;s"))
        val name = LinkNames.detect("example.com/long", "A very long article title that keeps going well past forty characters")
        assertEquals("A very long article title that keeps", name)
    }

    @Test
    fun `without a usable title the platform or site name is used`() {
        assertEquals("YouTube", LinkNames.detect("youtube.com/watch?v=1", null))
        assertEquals("Example", LinkNames.detect("https://www.example.co.uk/page", "https://www.example.co.uk/page"))
        assertEquals("Example", LinkNames.detect("blog.example.com", ""))
    }
}
