package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.links.SavedLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchTypesOffTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(context)

    private fun search(query: String, off: Set<SearchType>): List<SearchResult> = runBlocking {
        prefs.searchTypesOff = off
        val state = AppDrawerState(context, Constants.FLAG_LAUNCH_APP)
        state.links = listOf(SavedLink("gh", "GitHub", "https://github.com"))
        state.filter(query)
        state.currentResults
    }

    @Test
    fun `a type turned off gives no results of that kind`() {
        assertTrue(search("12*3", emptySet()).any { it is SearchResult.Calculator })
        assertFalse(search("12*3", setOf(SearchType.CALCULATOR)).any { it is SearchResult.Calculator })

        assertTrue(search("github", emptySet()).any { it is SearchResult.Link })
        assertFalse(search("github", setOf(SearchType.LINKS)).any { it is SearchResult.Link })

        prefs.chatGptEnabled = true
        assertTrue(search("new chat", emptySet()).any { it is SearchResult.ChatGptNewChat })
        assertFalse(search("new chat", setOf(SearchType.AI_CHATS)).any { it is SearchResult.ChatGptNewChat })
    }
}
