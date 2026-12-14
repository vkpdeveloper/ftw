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
        AgentWait.handedOff(app, AgentRules.Step.INSTALL, "com.android.vending", "Install")
        val given = AgentWait.handOff!!
        assertNull(given.changed)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, "com.spotify.music")
        assertEquals("installed com.spotify.music", given.changed)
    }

    @Test
    fun `an update counts as installed, not removed`() {
        AgentWait.handedOff(app, AgentRules.Step.INSTALL, "com.example.app", null)
        val given = AgentWait.handOff!!
        packageEvent(Intent.ACTION_PACKAGE_REMOVED, "com.example.app", replacing = true)
        assertNull(given.changed)
        packageEvent(Intent.ACTION_PACKAGE_REPLACED, "com.example.app", replacing = true)
        assertTrue(given.changed!!.startsWith("installed"))
    }

    @Test
    fun `a newer hand-off replaces the last one`() {
        AgentWait.handedOff(app, AgentRules.Step.INSTALL, "com.android.vending", "Install")
        AgentWait.handedOff(app, AgentRules.Step.SECRET, "com.example.bank", "  ")
        val given = AgentWait.handOff!!
        assertEquals(AgentRules.Step.SECRET, given.step)
        assertNull(given.label)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, "com.spotify.music")
        assertNull(given.changed)
    }
}
