package com.vkpdeveloper.ftw.link

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentIntentSpecTest {
    private fun parse(json: String): AgentIntentSpec = AgentIntentSpec.parse(JSONObject(json))

    private fun refused(json: String): String {
        try {
            parse(json)
        } catch (e: LinkError) {
            assertEquals("failed", e.code)
            return e.message.orEmpty()
        }
        fail("$json was taken")
        return ""
    }

    @Test
    fun `a timer takes whole seconds and shows by default`() {
        assertEquals(AgentIntentSpec.Timer(300, null, true), parse("""{"kind":"timer","seconds":300}"""))
        assertEquals(AgentIntentSpec.Timer(60, "Tea", false), parse("""{"kind":"timer","seconds":60,"message":"Tea","show":false}"""))
        assertTrue(parse("""{"kind":"timer","seconds":60,"show":false}""").quiet)
        assertFalse(parse("""{"kind":"timer","seconds":60}""").quiet)
        assertTrue(refused("""{"kind":"timer","seconds":0}""").contains("1 to 86400"))
        refused("""{"kind":"timer","seconds":86401}""")
        refused("""{"kind":"timer","seconds":1.5}""")
        refused("""{"kind":"timer"}""")
        refused("""{"kind":"timer","seconds":60,"message":"${"x".repeat(101)}"}""")
    }

    @Test
    fun `an alarm takes an hour and minutes`() {
        assertEquals(AgentIntentSpec.Alarm(7, 30, "Gym", true), parse("""{"kind":"alarm","hour":7,"minutes":30,"message":"Gym"}"""))
        refused("""{"kind":"alarm","hour":24,"minutes":0}""")
        refused("""{"kind":"alarm","hour":7,"minutes":60}""")
        refused("""{"kind":"alarm","hour":7}""")
    }

    @Test
    fun `links open only over http, https and geo`() {
        assertEquals(AgentIntentSpec.View("https://example.com/a?b=1", null, true), parse("""{"kind":"view","url":"https://example.com/a?b=1","new_tab":true}"""))
        val maps = parse("""{"kind":"view","url":"geo:0,0?q=cafe","pkg":"com.google.android.apps.maps"}""")
        assertEquals("com.google.android.apps.maps", maps.pkg)
        assertTrue(AgentIntentSpec.schemeAllowed("http://example.com"))
        assertFalse(AgentIntentSpec.schemeAllowed("intent://scan#Intent;end"))
        assertFalse(AgentIntentSpec.schemeAllowed("file:///sdcard/a.txt"))
        assertFalse(AgentIntentSpec.schemeAllowed("javascript:alert(1)"))
        assertFalse(AgentIntentSpec.schemeAllowed("https://"))
        assertFalse(AgentIntentSpec.schemeAllowed("https://exa mple.com"))
        assertFalse(AgentIntentSpec.schemeAllowed("content://contacts/people"))
        refused("""{"kind":"view","url":"tel:123"}""")
        refused("""{"kind":"view"}""")
        refused("""{"kind":"view","url":"https://example.com","pkg":"not a package"}""")
        // 4,000 Han characters from the computer, percent-encoded, still open.
        val encoded = "https://www.google.com/search?q=" + "%E6%BC%A2".repeat(4_000)
        assertEquals(encoded, (parse("""{"kind":"view","url":"$encoded"}""") as AgentIntentSpec.View).url)
        refused("""{"kind":"view","url":"https://a.com/${"a".repeat(AgentIntentSpec.MAX_URL)}"}""")
    }

    @Test
    fun `a share needs the app and the text`() {
        assertEquals(
            AgentIntentSpec.Share("com.google.android.keep", "Milk, eggs", "List"),
            parse("""{"kind":"share","pkg":"com.google.android.keep","text":"Milk, eggs","subject":"List"}"""),
        )
        refused("""{"kind":"share","text":"Milk"}""")
        refused("""{"kind":"share","pkg":"com.google.android.keep"}""")
        refused("""{"kind":"share","pkg":"com.google.android.keep","text":"${"x".repeat(10_001)}"}""")
    }

    @Test
    fun `a search goes to an app or the web`() {
        assertEquals(AgentIntentSpec.Search("weather", null), parse("""{"kind":"search","query":"weather"}"""))
        assertEquals("com.spotify.music", parse("""{"kind":"search","query":"jazz","pkg":"com.spotify.music"}""").pkg)
        refused("""{"kind":"search","query":"  "}""")
        refused("""{"kind":"search","query":null}""")
    }

    @Test
    fun `only a few Settings pages open`() {
        AgentIntentSpec.PAGES.forEach { assertEquals(AgentIntentSpec.Page(it), parse("""{"kind":"settings","page":"$it"}""")) }
        assertEquals(AgentIntentSpec.Page("wifi"), parse("""{"kind":"settings","page":"WiFi"}"""))
        assertTrue(refused("""{"kind":"settings","page":"security"}""").contains("wifi"))
        refused("""{"kind":"settings","page":"accounts"}""")
        refused("""{"kind":"settings"}""")
    }

    @Test
    fun `an unknown kind says the kinds`() {
        assertTrue(refused("""{"kind":"call","number":"123"}""").contains("timer"))
        assertTrue(refused("""{}""").contains("settings"))
        assertNull(parse("""{"kind":"timer","seconds":5}""").pkg)
    }
}
