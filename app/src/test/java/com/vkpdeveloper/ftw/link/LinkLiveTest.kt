package com.vkpdeveloper.ftw.link

import android.app.Application
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.homeline.LiveLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkLiveTest {
    private val now = 1_000_000_000_000L

    private fun line(key: String, kind: HomeLineKind, posted: Long, percent: Int? = null) =
        LiveLine(key, "pkg.$key", "App $key", kind, "Title $key", "Status $key", percent, null, posted)

    @Test
    fun `rides come before other live updates, newest first, with the fields the computer shows`() {
        val oldUpload = line("old", HomeLineKind.LIVE, posted = now - 60_000, percent = 40)
        val newUpload = line("new", HomeLineKind.LIVE, posted = now)
        val ride = line("ride", HomeLineKind.ORDER, posted = now - 120_000)

        val state = LinkLive.toJson(listOf(oldUpload, newUpload, ride), now)

        assertEquals("live.state", state.getString("t"))
        val items = state.getJSONArray("items")
        assertEquals(listOf("ride", "new", "old"), (0 until items.length()).map { items.getJSONObject(it).getString("key") })
        val first = items.getJSONObject(0)
        assertTrue(first.getBoolean("trip"))
        assertEquals("App ride", first.getString("appName"))
        assertEquals("Status ride", first.getString("status"))
        assertFalse(first.has("percent"))
        assertEquals(40, items.getJSONObject(2).getInt("percent"))
    }

    @Test
    fun `nothing live is an empty list, so the computer clears its card`() {
        assertEquals(0, LinkLive.toJson(emptyList(), now).getJSONArray("items").length())
    }
}
