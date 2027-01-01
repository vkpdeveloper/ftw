package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.Manifest
import android.app.Application
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.IndexedContact
import com.vkpdeveloper.ftw.helper.SettingsHelper
import com.vkpdeveloper.ftw.links.SavedLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Drawer search end to end: what a query lists first, and what opens on its own. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DrawerSearchTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun app(label: String) = AppModel(label, null, "pkg.${label.lowercase().replace(" ", "")}", null, false, Process.myUserHandle())

    private val apps = listOf(
        "Google Maps", "Google Pay", "Gmail", "YouTube", "YouTube Music", "Spotify", "Mywebcamtool", "Zee5", "🎵 Tunes",
    ).map(::app)

    private val state = AppDrawerState(context, Constants.FLAG_LAUNCH_APP).apply {
        setAppList(apps.toMutableList())
        setContacts(
            listOf(
                SearchResult.Contact("Mom", "+91 98450 12345", null),
                SearchResult.Contact("Ravi", "+91 99000 55555", null),
            ).map(::IndexedContact)
        )
    }

    @Before
    fun setUp() {
        Prefs(context).searchTypesOff = emptySet()
        Prefs(context).chatGptEnabled = false
        shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    @After
    fun clear() = SettingsHelper.clearCache()

    private fun search(query: String): List<SearchResult> = runBlocking {
        state.filter(query)
        state.currentResults
    }

    private fun labels(query: String) = search(query).map { it.label }

    /** What opening the one result left while typing does: the app's label, or null. */
    private fun autoOpens(query: String, byEnter: Boolean = false): String? {
        search(query)
        var opened: String? = null
        state.launchSingleIfAvailable({ opened = it.appLabel }, {}, {}, byEnter)
        return opened
    }

    @Test
    fun `parts of a name, joined words and initials find the app first`() {
        assertEquals("Google Maps", labels("goo ma").first())
        assertEquals("Google Maps", labels("maps google").first())
        assertEquals("Google Pay", labels("gpay").first())
        assertEquals("YouTube", labels("yt").first())
        assertEquals("YouTube Music", labels("ytm").first())
    }

    @Test
    fun `a loose single match waits for Enter instead of opening on its own`() {
        // Letters inside a word, and a typo: the next letter may change everything.
        assertEquals(null, autoOpens("webcamto"))
        assertEquals("Mywebcamtool", autoOpens("webcamto", byEnter = true))
        assertEquals(null, autoOpens("spotfy"))
        assertEquals("Spotify", autoOpens("spotfy", byEnter = true))
        // A real start opens as before.
        assertEquals("Spotify", autoOpens("spot"))
    }

    @Test
    fun `an emoji typed alone finds the app named with it`() {
        assertEquals(listOf("🎵 Tunes"), search("🎵").filterIsInstance<SearchResult.App>().map { it.label })
    }

    @Test
    fun `results say which query they belong to`() {
        search("gma")
        assertEquals("gma", state.resultsQuery)
    }

    @Test
    fun `a contact found after a verb ranks by the name`() {
        // On the whole query she scored nothing and wasn't listed at all.
        val results = search("call mom")
        val mom = results.indexOfFirst { it is SearchResult.Contact && it.name == "Mom" }
        assertTrue(results.toString(), mom in 0..2)
        assertFalse(results.any { it is SearchResult.Contact && it.name == "Ravi" })
    }

    @Test
    fun `a name with a digit doesn't list contacts whose number holds it`() {
        val results = search("zee5")
        assertEquals("Zee5", results.first().label)
        assertFalse(results.any { it is SearchResult.Contact })
        // A real part of a number still finds them.
        assertTrue(search("98450").any { it is SearchResult.Contact && it.name == "Mom" })
    }

    @Test
    fun `settings are found from any word and written together`() {
        assertTrue(labels("size").contains("Text size"))
        assertTrue(labels("doubletap").contains("Double-tap to lock"))
    }

    @Test
    fun `a setting found by its keyword ranks by that match`() {
        // "webcam" is a keyword of the Camera page; the app only holds the letters.
        val found = labels("webcam")
        assertTrue(found.toString(), found.indexOf("Camera") in 0 until found.indexOf("Mywebcamtool"))
    }

    @Test
    fun `a renamed link is found by its new name only`() {
        fun links(query: String) = search(query).filterIsInstance<SearchResult.Link>().map { it.label }
        state.links = listOf(SavedLink("1", "Recipes", "https://example.com"))
        assertEquals(listOf("Recipes"), links("recipes"))
        state.links = listOf(SavedLink("1", "Kitchen", "https://example.com"))
        assertEquals(emptyList<String>(), links("recipes"))
        assertEquals(listOf("Kitchen"), links("kitchen"))
    }

    @Test
    fun `a search that lists subscriptions waits for them, so the one app beside them stays closed`() = runBlocking {
        state.setAppList(mutableListOf(app("Substack")))
        val items = CompletableDeferred<List<SearchResult.SubscriptionItem>>()
        state.subscriptionItems = items
        // Any other search is done without them.
        state.filter("substa")
        assertEquals("substa", state.resultsQuery)

        val waiting = launch { state.filter("subs") }
        yield()
        items.complete(listOf(SearchResult.SubscriptionItem("Netflix", 649.0, "Due 5 Jan")))
        waiting.join()
        assertTrue(state.currentResults.any { it is SearchResult.SubscriptionsList })
        assertFalse(state.launchSingleIfAvailable({}, {}, {}))
    }

    @Test
    fun `clipboard search ignores accents and spacing`() {
        assertTrue(textContains("Café Coffee Day order", "cafe coffee"))
        assertTrue(textContains("OTP 4321", "otp4321"))
        assertFalse(textContains("hello", "bye"))
    }

    @Test
    fun `only number-like queries match phone numbers`() {
        assertEquals("", numberQueryDigits("zee5"))
        assertEquals("", numberQueryDigits("98"))
        assertEquals("+9198450", numberQueryDigits("+91 98450"))
    }
}
