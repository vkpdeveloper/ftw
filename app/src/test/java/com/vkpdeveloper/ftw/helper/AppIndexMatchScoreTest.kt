package com.vkpdeveloper.ftw.helper

import android.app.Application
import android.os.Process
import com.vkpdeveloper.ftw.data.AppModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppIndexMatchScoreTest {
    private fun app(label: String, vararg aliases: String) = IndexedApp(
        model = AppModel(label, null, "pkg.$label", null, false, Process.myUserHandle()),
        label = SearchMatcher.Prepared(label),
        aliasesCompact = aliases.map(SearchMatcher::compact),
    )

    @Test
    fun `an alias keeps its tier for ranking`() {
        val hdfc = app("HDFC Bank", "bank")
        val baroda = app("Bank of Baroda")
        // The alias is exact, the other app only starts with it.
        assertEquals(100, AppIndex.matchScore(hdfc, "bank"))
        assertEquals(95, AppIndex.matchScore(baroda, "bank"))
        assertEquals(90, AppIndex.matchScore(app("Uber", "cabs"), "cab"))
    }

    @Test
    fun `a whole word ties with a name start so usage decides`() {
        assertEquals(95, AppIndex.matchScore(app("Google Pay"), "pay"))
        assertEquals(95, AppIndex.matchScore(app("Paytm"), "pay"))
    }

    @Test
    fun `word starts score like the rest of search`() {
        assertEquals(95, AppIndex.matchScore(app("Google Maps"), "maps"))
        assertEquals(90, AppIndex.matchScore(app("Google Maps"), "ma"))
        assertEquals(0, AppIndex.matchScore(app("Google Maps"), "zz"))
    }

    @Test
    fun `a renamed app is still found by the name it came with, under the new name`() {
        val renamed = app("Chats").copy(originalLabel = SearchMatcher.Prepared("WhatsApp"))
        assertEquals(90, AppIndex.matchScore(renamed, "whatsapp"))
        assertEquals(90, AppIndex.matchScore(renamed, "whats"))
        assertEquals(100, AppIndex.matchScore(renamed, "chats"))
        assertEquals(0, AppIndex.matchScore(renamed, "telegram"))
    }

    @Test
    fun `renaming and renaming back keeps the name it came with`() {
        val original = app("WhatsApp")
        val renamed = AppIndex.withLabel(original, "Chats")
        assertEquals("Chats", renamed.model.appLabel)
        assertEquals(100, AppIndex.matchScore(renamed, "chats"))
        assertEquals(90, AppIndex.matchScore(renamed, "whatsapp"))
        val back = AppIndex.withLabel(renamed, "WhatsApp")
        assertEquals(null, back.originalLabel)
        assertEquals(100, AppIndex.matchScore(back, "whatsapp"))
    }

    @Test
    fun `an emoji in the name finds the app, a blank query nothing`() {
        assertEquals(SearchMatcher.CONTAINS, AppIndex.matchScore(app("🎵 Music"), "🎵"))
        assertEquals(0, AppIndex.matchScore(app("Music"), "🎵"))
        assertEquals(0, AppIndex.matchScore(app("Music", "tunes"), "  "))
    }
}
