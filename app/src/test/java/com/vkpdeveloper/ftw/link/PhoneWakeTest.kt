package com.vkpdeveloper.ftw.link

import android.app.Application
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneWakeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `a phone that is on and unlocked is left alone`() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        val reply = PhoneWake.wake(app)
        assertTrue(reply.getBoolean("wasOn"))
        assertFalse(reply.getBoolean("locked"))
        assertFalse(reply.getBoolean("asked"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `a phone with its screen off opens the wake window`() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        val reply = PhoneWake.wake(app)
        assertFalse(reply.getBoolean("wasOn"))
        assertTrue(reply.getBoolean("asked"))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(WakeActivity::class.java.name, started.component?.className)
    }

    @Test
    fun `the wake window shows over the lock screen and turns the screen on`() {
        val activity = Robolectric.buildActivity(WakeActivity::class.java).setup().get()
        assertTrue(shadowOf(activity).getTurnScreenOn())
        assertTrue(shadowOf(activity).getShowWhenLocked())
    }

    @Test
    fun `wake is a Phone screen request`() {
        val screen = LinkPermissions.all.single { it.key == "screen" }
        assertTrue(PhoneWake.FEATURE in screen.features)
        assertTrue(screen.types.any { PhoneWake.REQUEST.startsWith(it) })
    }
}
