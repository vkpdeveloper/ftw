package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlockedCapabilitiesTest {
    @Test
    fun `missing accesses map to the switch that fixes them`() {
        assertEquals(Capability.CONTACTS, blocked("contacts_permission")?.capability)
        assertEquals(Capability.USAGE_STATS, blocked("usage_access_missing")?.capability)
        assertEquals(Capability.OVERLAY, blocked("overlay_permission")?.capability)
        assertEquals(Capability.DEFAULT_LAUNCHER, blocked("not_home_app")?.capability)
        assertEquals(Capability.DND_ACCESS, blocked("command_unavailable", JSONObject().put("command", "dnd_on"))?.capability)
    }

    @Test
    fun `other failures and successes offer nothing`() {
        assertNull(blocked("contact_not_found"))
        assertNull(blocked("command_unavailable", JSONObject().put("command", "wifi")))
        assertNull(BlockedCapabilities.from(JSONObject().put("ok", true)))
        assertNull(BlockedCapabilities.from("not json", "{}"))
    }

    private fun blocked(code: String, args: JSONObject? = null) =
        BlockedCapabilities.from(JSONObject().put("ok", false).put("error", JSONObject().put("code", code)), args)
}
