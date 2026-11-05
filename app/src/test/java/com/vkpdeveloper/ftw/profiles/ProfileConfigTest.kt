package com.vkpdeveloper.ftw.profiles

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppearanceConfig
import com.vkpdeveloper.ftw.config.HomeApp
import com.vkpdeveloper.ftw.config.HomeConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileConfigTest {

    private val work = Profile(
        id = "work",
        name = "Work",
        ink = "ice",
        essentials = listOf(HomeApp(1, "Slack", "com.slack"), HomeApp(2, "Docs", "link:abc")),
        appsNum = 2,
        views = listOf(Profile.VIEW_TASKS),
        habits = listOf("h1"),
        pausedApps = listOf("com.game"),
        notifications = Profile.NOTIFICATIONS_ESSENTIALS,
        dnd = Dnd(calls = "contacts", repeatCallers = false),
        ringer = "vibrate",
        grayscale = true,
        workApps = true,
        switchWhen = listOf(
            ProfileRule.Time(setOf(1, 2, 3, 4, 5), "09:00", "18:00"),
            ProfileRule.Wifi("Office"),
            ProfileRule.Bluetooth("AA:BB", "Car"),
            ProfileRule.Headphones,
            ProfileRule.Place(52.52, 13.405, 100, "Office"),
        ),
    )

    @Test
    fun `a profile survives json with every option and rule`() {
        assertEquals(work, Profile.fromJson(JSONObject(work.toJson().toString())))
    }

    @Test
    fun `profiles survive config json in order`() {
        val profiles = listOf(work, Profile.PERSONAL.copy(dnd = Dnd()))
        val restored = AppConfig.fromJson(JSONObject(AppConfig(profiles = profiles).toJson().toString()))
        assertEquals(profiles, restored.profiles)
    }

    @Test
    fun `a file from before profiles leaves them alone`() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).profiles)
    }

    @Test
    fun `bad rules and duplicate profiles are dropped`() {
        val json = JSONArray()
            .put(JSONObject().put("id", "a").put("name", "A").put("switchWhen", JSONArray()
                .put(JSONObject().put("type", "time").put("days", JSONArray()).put("from", "09:00").put("to", "10:00"))
                .put(JSONObject().put("type", "time").put("days", JSONArray().put(1)).put("from", "9am").put("to", "10:00"))
                .put(JSONObject().put("type", "teleport"))
                .put(JSONObject().put("type", "wifi").put("ssid", "Home"))))
            .put(JSONObject().put("id", "a").put("name", "Again"))
            .put(JSONObject().put("name", "No id"))
        val profiles = Profile.listFromJson(json)
        assertEquals(1, profiles.size)
        assertEquals(listOf<ProfileRule>(ProfileRule.Wifi("Home")), profiles.single().switchWhen)
    }

    @Test
    fun `Personal keeps its home at the top level`() {
        val personal = JSONObject().put("id", Profile.PERSONAL_ID).put("name", "Me").put("ink", "rose")
            .put("essentials", JSONArray().put(HomeApp(1, "Maps", "maps").toJson()))
            .put("switchWhen", JSONArray().put(JSONObject().put("type", "headphones")))
        val parsed = Profile.fromJson(personal)!!
        assertNull(parsed.ink)
        assertNull(parsed.essentials)
        assertEquals(emptyList<ProfileRule>(), parsed.switchWhen)
        assertEquals("Me", parsed.name)
    }

    @Test
    fun `while another profile is on, the file's top level still describes Personal`() {
        val personalHome = HomeLayer(listOf(HomeApp(1, "Phone", "dialer")), 1, "paper")
        val live = AppConfig(
            home = HomeConfig(apps = work.essentials!!, appsNum = 2),
            appearance = AppearanceConfig(ink = "ice"),
        )
        val folded = ProfileFold.toConfig(live, "work", personalHome, listOf(work.copy(essentials = null, ink = null), Profile.PERSONAL))
        assertEquals(personalHome.apps, folded.home.apps)
        assertEquals(1, folded.home.appsNum)
        assertEquals("paper", folded.appearance.ink)
        val savedWork = folded.profiles!!.first()
        assertEquals(work.essentials, savedWork.essentials)
        assertEquals("ice", savedWork.ink)
    }

    @Test
    fun `on Personal nothing is folded`() {
        val live = AppConfig(appearance = AppearanceConfig(ink = "rose"))
        val folded = ProfileFold.toConfig(live, Profile.PERSONAL_ID, null, listOf(work, Profile.PERSONAL))
        assertEquals("rose", folded.appearance.ink)
        assertEquals(listOf(work, Profile.PERSONAL), folded.profiles)
    }

    @Test
    fun `a profile without its own home falls back to the one it was made from`() {
        val fallback = HomeLayer(listOf(HomeApp(1, "Phone", "dialer")), 1, "paper")
        assertEquals(fallback, Profile(id = "x", name = "X").layer(fallback))
        assertEquals("ice", work.layer(fallback).ink)
    }
}
