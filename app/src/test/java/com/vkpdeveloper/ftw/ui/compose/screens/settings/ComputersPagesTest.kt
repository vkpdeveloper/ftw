package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ComputersPagesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var prefs: Prefs

    @Before
    fun setUp() {
        prefs = Prefs(app)
        prefs.companionClipboard = false
        prefs.companionCamera = false
        prefs.companionNotifications = false
        prefs.companionCalls = false
        prefs.companionCallLog = false
        prefs.companionTexts = false
        prefs.companionPhotos = false
        prefs.companionFiles = false
        prefs.companionScreenTime = false
    }

    private fun count(granted: Boolean, controlOn: Boolean = false, fullBuild: Boolean = true) =
        computersCanUseOn(prefs, granted = { granted }, controlOn = controlOn, fullBuild = fullBuild)

    @Test
    fun `nothing on counts nothing`() {
        assertEquals(0, count(granted = true))
    }

    @Test
    fun `every switch on counts all ten in the full build`() {
        prefs.companionClipboard = true
        prefs.companionCamera = true
        prefs.companionNotifications = true
        prefs.companionCalls = true
        prefs.companionCallLog = true
        prefs.companionTexts = true
        prefs.companionPhotos = true
        prefs.companionFiles = true
        prefs.companionScreenTime = true
        assertEquals(10, count(granted = true, controlOn = true))
    }

    @Test
    fun `the Play build leaves out texts, call history and phone files`() {
        prefs.companionCallLog = true
        prefs.companionTexts = true
        prefs.companionFiles = true
        prefs.companionClipboard = true
        assertEquals(1, count(granted = true, fullBuild = false))
    }

    @Test
    fun `a switch without its Android access is not counted`() {
        prefs.companionNotifications = true
        prefs.companionPhotos = true
        prefs.companionClipboard = true
        assertEquals(1, count(granted = false))
        val onlyNotifications = computersCanUseOn(
            prefs,
            granted = { it == Capability.NOTIFICATION_LISTENER },
            controlOn = false,
            fullBuild = true,
        )
        assertEquals(2, onlyNotifications)
    }

    @Test
    fun `the download link goes to the computer app's site`() {
        val chooser = computerAppShareIntent()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertTrue(send.getStringExtra(Intent.EXTRA_TEXT)!!.contains("https://calmos.app"))
    }

    @Test
    fun `settings search finds the remote on Computers`() {
        val remote = SettingsSearchIndex.ENTRIES.single { it.label == "Remote" }
        assertEquals(SettingsPane.COMPUTERS, remote.pane)
        assertTrue("slides" in remote.keywords)
    }
}
