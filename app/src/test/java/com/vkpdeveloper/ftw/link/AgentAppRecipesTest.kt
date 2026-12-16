package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentAppRecipes.Launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.TimeZone

class AgentAppRecipesTest {
    private fun recipe(pkg: String, name: String, takes: (Launch) -> Boolean = { false }) =
        AgentAppRecipes.forApp(pkg, takes).first { it.name == name }

    private fun build(pkg: String, name: String, values: Map<String, String>, takes: (Launch) -> Boolean = { false }): Launch {
        val r = recipe(pkg, name, takes)
        return r.build(AgentAppRecipes.check(r.params, values), pkg)
    }

    private fun refused(block: () -> Unit): String {
        try {
            block()
        } catch (e: LinkError) {
            assertEquals("failed", e.code)
            return e.message.orEmpty()
        }
        fail("it was taken")
        return ""
    }

    @Test
    fun `maps navigates and finds places with the words encoded`() {
        val nav = build(AgentAppRecipes.MAPS, "navigate", mapOf("to" to "MG Road, Bengaluru", "mode" to "walk"))
        assertEquals(Launch(AgentAppRecipes.VIEW, "google.navigation:q=MG%20Road%2C%20Bengaluru&mode=w", AgentAppRecipes.MAPS), nav)
        assertEquals("google.navigation:q=Home", build(AgentAppRecipes.MAPS, "navigate", mapOf("to" to "Home")).data)
        assertEquals("geo:0,0?q=coffee%20%26%20cake", build(AgentAppRecipes.MAPS, "find_place", mapOf("query" to "coffee & cake")).data)
        assertTrue(refused { build(AgentAppRecipes.MAPS, "navigate", mapOf("to" to "x", "mode" to "fly")) }.contains("mode"))
    }

    @Test
    fun `an app only gets its own recipes and the ones it takes`() {
        assertEquals(listOf("navigate", "find_place"), AgentAppRecipes.forApp(AgentAppRecipes.MAPS) { false }.map { it.name })
        assertEquals(listOf("chat"), AgentAppRecipes.forApp("com.whatsapp.w4b") { false }.map { it.name })
        assertTrue(AgentAppRecipes.forApp("com.example") { false }.isEmpty())
        val dialer = AgentAppRecipes.forApp("com.example.dialer") { it.action == AgentAppRecipes.DIAL && it.pkg == "com.example.dialer" }
        assertEquals(listOf("dial"), dialer.map { it.name })
        assertEquals("r.dial", dialer.single().id)
    }

    @Test
    fun `a chat opens with the number's digits and its text typed in`() {
        val chat = build("com.whatsapp", "chat", mapOf("phone" to "+91 98765-43210", "text" to "On my way"))
        assertEquals("https://api.whatsapp.com/send?phone=919876543210&text=On%20my%20way", chat.data)
        assertEquals("com.whatsapp", chat.pkg)
        assertTrue(refused { build("com.whatsapp", "chat", mapOf("phone" to "123")) }.contains("country code"))
    }

    @Test
    fun `params are checked by name, length and need`() {
        val nav = recipe(AgentAppRecipes.MAPS, "navigate")
        assertTrue(refused { AgentAppRecipes.check(nav.params, mapOf()) }.startsWith("Give to"))
        assertTrue(refused { AgentAppRecipes.check(nav.params, mapOf("to" to "x", "speed" to "fast")) }.contains("It takes to, mode"))
        assertTrue(refused { AgentAppRecipes.check(nav.params, mapOf("to" to "x".repeat(301))) }.contains("at most 300"))
        assertEquals(mapOf("to" to "Home"), AgentAppRecipes.check(nav.params, mapOf("TO" to "  Home ", "mode" to " ")))
        assertTrue(refused { AgentAppRecipes.check(emptyList(), mapOf("x" to "y")) }.contains("no params"))
    }

    @Test
    fun `dial and text never call or send and keep the number's own signs`() {
        val takes: (Launch) -> Boolean = { true }
        assertEquals("tel:%2B91%2A123%23", build("com.example.phone", "dial", mapOf("number" to "+91 *123#"), takes).data)
        val text = build("com.example.sms", "text", mapOf("number" to "98765 43210", "text" to "hi"), takes)
        assertEquals(AgentAppRecipes.SENDTO, text.action)
        assertEquals("smsto:9876543210", text.data)
        assertEquals(mapOf("sms_body" to "hi"), text.extras)
    }

    @Test
    fun `a mail is written with its address, subject and words`() {
        assertEquals("mailto:a@b.co,c%2Bd@e.org?subject=Hi%20there&body=See%20you", AgentAppRecipes.mailto("a@b.co; c+d@e.org", "Hi there", "See you"))
        assertEquals("mailto:", AgentAppRecipes.mailto(null, null, null))
        assertTrue(refused { AgentAppRecipes.mailto("not an address", null, null) }.contains("isn't a mail address"))
    }

    @Test
    fun `an event's times are read in the phone's zone, a day alone as all day`() {
        val ist = TimeZone.getTimeZone("Asia/Kolkata")
        assertEquals(1_766_302_200_000L to true, AgentAppRecipes.time("2025-12-21 13:00", "start", ist))
        assertEquals(1_766_275_200_000L to false, AgentAppRecipes.time("2025-12-21", "start", ist))
        assertTrue(refused { AgentAppRecipes.time("21/12/2025", "start", ist) }.contains("YYYY-MM-DD"))
        assertTrue(refused { AgentAppRecipes.time("2025-02-30", "start", ist) }.contains("isn't a real"))
        val event = build("com.example.cal", "new_event", mapOf("title" to "Lunch", "start" to "2025-12-21"), { true })
        assertEquals(true, event.extras["allDay"])
        assertEquals(86_400_000L, (event.extras["endTime"] as Long) - (event.extras["beginTime"] as Long))
    }

    @Test
    fun `the store opens an app's page only for a package name`() {
        assertEquals("market://details?id=com.whatsapp", build(AgentAppRecipes.PLAY_STORE, "app_page", mapOf("pkg" to "com.whatsapp")).data)
        assertTrue(refused { build(AgentAppRecipes.PLAY_STORE, "app_page", mapOf("pkg" to "x&y=1")) }.contains("package name"))
    }

    @Test
    fun `encoding keeps only unreserved characters`() {
        assertEquals("a-b._~%20%2F%3F%26%3D%E0%A4%B9", AgentAppRecipes.enc("a-b._~ /?&=ह"))
    }
}
