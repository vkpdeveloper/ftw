package com.vkpdeveloper.ftw.helper

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeepModeBlockedAppsTest {

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `the usual apps are blocked until a list is picked`() {
        assertNull(Prefs(context).deepModeBlockedApps)
        assertEquals(DeepModeApps.DEFAULT, DeepModeManager.blockedApps(context))
        assertTrue(DeepModeManager.isBlockedApp("com.instagram.android"))
    }

    @Test
    fun `a picked list replaces the usual one`() {
        DeepModeManager.setBlockedApps(context, setOf("com.example.game"))
        assertTrue(DeepModeManager.isBlockedApp("com.example.game"))
        assertFalse(DeepModeManager.isBlockedApp("com.instagram.android"))
    }

    @Test
    fun `an empty list blocks nothing`() {
        DeepModeManager.setBlockedApps(context, emptySet())
        assertEquals(emptySet<String>(), Prefs(context).deepModeBlockedApps)
        assertFalse(DeepModeManager.isBlockedApp("com.instagram.android"))
    }

    @Test
    fun `the default length is remembered`() {
        assertEquals(DeepModeTime.DEFAULT_MINUTES, DeepModeManager.defaultMinutes(context))
        Prefs(context).deepModeDefaultMinutes = 50
        assertEquals(50, DeepModeManager.defaultMinutes(context))
    }
}
