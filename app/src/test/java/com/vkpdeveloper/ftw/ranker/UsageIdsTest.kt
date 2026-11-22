package com.vkpdeveloper.ftw.ranker

import android.app.Application
import android.os.UserHandle
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UsageIdsTest {
    private val personal = UserHandle.getUserHandleForUid(0)
    private val work = UserHandle.getUserHandleForUid(10 * 100_000)

    @Test
    fun `every kind of result has one id wherever it is opened`() {
        val app = SearchResult.App("WhatsApp", "com.whatsapp", null, null, personal)
        assertEquals("app:com.whatsapp|0", app.usageId())
        // Home, Essentials and the assistant build the same id from the package and profile.
        assertEquals(app.usageId(), UsageIds.app("com.whatsapp", personal))

        val link = SearchResult.Link(SavedLink("abc", "Docs", "https://docs.example.com"))
        assertEquals(UsageIds.link("abc"), link.usageId())

        val shortcut = SearchResult.Shortcut(PinnedShortcut("com.android.chrome", "pwa1", "Maps", personal))
        assertEquals("shortcut:com.android.chrome/pwa1", shortcut.usageId())

        assertEquals("contact:+919876543210", SearchResult.Contact("Asha", "+91 98765-43210", null).usageId())
    }

    @Test
    fun `a work profile app learns apart from the personal one`() {
        val personalId = UsageIds.app("com.whatsapp", personal)
        val workId = UsageIds.app("com.whatsapp", work)
        assertEquals("app:com.whatsapp|10", workId)
        assertNotEquals(personalId, workId)
        assertEquals("com.whatsapp", UsageIds.packageOf(workId))
        assertNull(UsageIds.packageOf("link:abc"))
    }

    @Test
    fun `old ranker ids move to today's form`() {
        assertEquals("app:com.whatsapp|0", UsageIds.fromLegacy("app:com.whatsapp|UserHandle{0}"))
        assertEquals("app:com.whatsapp|10", UsageIds.fromLegacy("app:com.whatsapp|UserHandle{10}"))
        assertEquals("contact:+919876543210", UsageIds.fromLegacy("contact:+91 98765 43210"))
        assertEquals("link:abc", UsageIds.fromLegacy("link:abc"))
        assertNull(UsageIds.fromLegacy("smart:CALCULATOR"))
    }
}
