package com.vkpdeveloper.ftw.link

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AgentWaitTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun packageEvent(action: String, pkg: String, replacing: Boolean = false) {
        app.sendBroadcast(Intent(action, Uri.parse("package:$pkg")).putExtra(Intent.EXTRA_REPLACING, replacing))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `an install handed to the person is done once Android adds the app`() {
        AgentWait.handedOff(app, AgentHandOff.Kind.INSTALL, "com.android.vending", "Install")
        val given = AgentWait.handOff!!
        assertNull(given.installed)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, "com.spotify.music")
        assertEquals("installed com.spotify.music", given.installed)
    }

    @Test
    fun `an update counts as installed, not removed`() {
        AgentWait.handedOff(app, AgentHandOff.Kind.INSTALL, "com.example.app", null)
        val given = AgentWait.handOff!!
        packageEvent(Intent.ACTION_PACKAGE_REMOVED, "com.example.app", replacing = true)
        assertNull(given.installed)
        packageEvent(Intent.ACTION_PACKAGE_REPLACED, "com.example.app", replacing = true)
        assertTrue(given.installed!!.startsWith("installed"))
    }

    @Test
    fun `a newer hand-off replaces the last one`() {
        AgentWait.handedOff(app, AgentHandOff.Kind.INSTALL, "com.android.vending", "Install")
        AgentWait.handedOff(app, AgentHandOff.Kind.SECRET, "com.example.bank", "  ")
        val given = AgentWait.handOff!!
        assertEquals(AgentHandOff.Kind.SECRET, given.kind)
        assertNull(given.label)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, "com.spotify.music")
        assertNull(given.installed)
    }

    @Test
    fun `Done and Cancel answer only their own hand-off`() {
        val first = AgentWait.handedOff(app, AgentHandOff.Kind.AGENT, "com.example.app", "Verify")
        val second = AgentWait.handedOff(app, AgentHandOff.Kind.AGENT, "com.example.app", "Verify")
        AgentWait.answer(first.id, done = true)
        assertNull(second.answer)
        AgentWait.answer(second.id, done = false)
        assertEquals("cancelled", second.answer)
    }

    @Test
    fun `screen events with no wait running are ignored`() {
        AgentWait.screenChanged()
        AgentWait.screenChanged()
    }
}
