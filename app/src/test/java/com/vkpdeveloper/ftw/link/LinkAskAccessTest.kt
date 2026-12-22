package com.vkpdeveloper.ftw.link

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The computer's bar: each new request and event sits with its neighbours in a computer's access. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkAskAccessTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `the bar's messages go with their neighbours`() {
        assertEquals("device", LinkPermissions.accessFor("system.run")?.key)
        assertEquals("device", LinkPermissions.accessFor("clock.set")?.key)
        assertEquals("device", LinkPermissions.accessFor("device.glance")?.key)
        assertEquals("calls", LinkPermissions.accessFor("contacts.list")?.key)
        assertEquals("calls", LinkPermissions.accessFor("contacts.changed")?.key)
        assertEquals("apps", LinkPermissions.accessFor("apps.changed")?.key)
        assertEquals("phonefiles", LinkPermissions.accessFor("files.search")?.key)
        assertEquals("phonefiles", LinkPermissions.accessFor("files.trashEmpty")?.key)
    }

    @Test
    fun `each new feature name belongs to one access`() {
        mapOf(
            LinkSystem.FEATURE to "device",
            LinkSystem.CLOCK_FEATURE to "device",
            LinkGlance.FEATURE to "device",
            LinkContacts.FEATURE to "calls",
            LinkAppsChanged.FEATURE to "apps",
            LinkPhoneFiles.SEARCH_FEATURE to "phonefiles",
            LinkPhoneFiles.MANAGER_FEATURE to "phonefiles",
            LinkPhoneFiles.REPLACE_FEATURE to "phonefiles",
            LinkPhoneFiles.RANGE_FEATURE to "phonefiles",
        ).forEach { (feature, key) ->
            assertEquals(feature, listOf(key), LinkPermissions.all.filter { feature in it.features }.map { it.key })
        }
    }

    @Test
    fun `turning device off hides the bar's phone actions from that computer`() {
        LinkPermissions.clear(context)
        val device = LinkPermissions.all.first { it.key == "device" }
        LinkPermissions.set(context, "aaaa", device, false)

        assertFalse(LinkPermissions.allows(context, "aaaa", "system.run"))
        assertFalse(LinkPermissions.allows(context, "aaaa", "clock.set"))
        assertTrue(LinkPermissions.allows(context, "bbbb", "system.run"))
        val features = listOf("device", LinkSystem.FEATURE, LinkSystem.CLOCK_FEATURE, LinkGlance.FEATURE, LinkContacts.FEATURE, LinkAppsChanged.FEATURE)
        val hello = JSONObject().put("t", "hello").put("features", JSONArray(features))
        val filtered = LinkPermissions.filterHello(context, "aaaa", hello).getJSONArray("features")
        assertEquals(listOf(LinkContacts.FEATURE, LinkAppsChanged.FEATURE), List(filtered.length()) { filtered.getString(it) })
        LinkPermissions.forget(context, "aaaa")
    }
}
