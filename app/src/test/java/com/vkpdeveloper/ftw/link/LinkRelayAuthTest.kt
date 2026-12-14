package com.vkpdeveloper.ftw.link

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkRelayAuthTest {
    @Test
    fun `PKCE challenge matches RFC 7636`() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", LinkRelayAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun `a refresh answered after a sign-out or a new sign-in changes nothing`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("link_relay", Context.MODE_PRIVATE)
        val fresh = JSONObject().put("token", "fresh").put("expiresAt", 1L)

        prefs.edit().putString("token", "old").commit()
        prefs.edit().remove("token").commit()
        LinkRelayAuth.applyRefresh(context, "old", 200, fresh)
        assertNull(LinkRelayAuth.token(context))

        prefs.edit().putString("token", "new").commit()
        LinkRelayAuth.applyRefresh(context, "old", 401, null)
        assertEquals("new", LinkRelayAuth.token(context))

        LinkRelayAuth.applyRefresh(context, "new", 200, fresh)
        assertEquals("fresh", LinkRelayAuth.token(context))
    }
}
