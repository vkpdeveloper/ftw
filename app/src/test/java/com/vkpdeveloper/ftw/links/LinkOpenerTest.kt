package com.vkpdeveloper.ftw.links

import android.app.Application
import android.provider.Browser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkOpenerTest {
    private fun appId(link: SavedLink) =
        LinkOpener.viewIntent(link).getStringExtra(Browser.EXTRA_APPLICATION_ID)

    @Test
    fun `reopening a link reuses its browser tab and each link keeps its own`() {
        val github = SavedLink("a", "GitHub", "https://github.com")
        val renamed = github.copy(name = "Code", url = "https://github.com/vkpdeveloper")
        val news = SavedLink("b", "News", "https://news.ycombinator.com")

        assertEquals(appId(github), appId(renamed))
        assertNotEquals(appId(github), appId(news))
    }

    @Test
    fun `leaves the browser choice to the system default`() {
        assertNull(LinkOpener.viewIntent(SavedLink("a", "GitHub", "https://github.com")).`package`)
    }
}
