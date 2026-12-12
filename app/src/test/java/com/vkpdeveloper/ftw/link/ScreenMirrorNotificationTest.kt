package com.vkpdeveloper.ftw.link

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ScreenMirrorNotificationTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the title names the computer that controls the phone`() {
        assertEquals("macmini is controlling this phone", ScreenMirror.shareTitle("macmini", controlled = true))
        assertEquals("macmini can see this phone's screen", ScreenMirror.shareTitle("macmini", controlled = false))
    }

    @Test
    fun `a computer with no name still gets a sentence`() {
        assertEquals("Your computer is controlling this phone", ScreenMirror.shareTitle("  ", controlled = true))
    }

    @Test
    fun `while controlled it says so and has both stops`() {
        val n = ScreenMirror.notification(app, "macmini", controlled = true)
        assertEquals("macmini is controlling this phone", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(listOf("Stop control", "Stop sharing"), n.actions.map { it.title.toString() })
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertNotNull(n.deleteIntent)
    }

    @Test
    fun `view only has one stop`() {
        val n = ScreenMirror.notification(app, "macmini")
        assertEquals("macmini can see this phone's screen", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(listOf("Stop"), n.actions.map { it.title.toString() })
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    @Test
    fun `no notifications means no control`() {
        val nm = app.getSystemService(NotificationManager::class.java)
        assertTrue(ScreenMirror.canNotify(app))
        shadowOf(nm).setNotificationsEnabled(false)
        assertFalse(ScreenMirror.canNotify(app))
    }

    @Test
    fun `a sharing channel turned off means no control`() {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("link_screen", "Screen sharing", NotificationManager.IMPORTANCE_NONE))
        assertFalse(ScreenMirror.canNotify(app))
    }

    @Test
    fun `the keep-awake window shows nothing and takes no touches`() {
        val p = PhoneControlService.awakeParams()
        assertEquals(1, p.width)
        assertEquals(1, p.height)
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, p.type)
        assertTrue(p.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        assertTrue(p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
    }
}
