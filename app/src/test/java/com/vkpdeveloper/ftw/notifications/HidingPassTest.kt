package com.vkpdeveloper.ftw.notifications

import android.app.Application
import android.app.Notification
import android.os.Looper
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which posts make [NotificationHider] go through the whole shade. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HidingPassTest {
    class Listener : NotificationListenerService() {
        var shade = emptyArray<StatusBarNotification>()
        var passes = 0

        override fun getActiveNotifications(): Array<StatusBarNotification> {
            passes++
            return shade
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val listener = Robolectric.buildService(Listener::class.java).create().get()
    private val hider = NotificationHider(listener)

    @Before
    fun hideUntilTheShadeOpens() {
        context.getSharedPreferences("com.vkpdeveloper.ftw", 0).edit { putBoolean(Prefs.NOTIFICATIONS_ONLY_IN_SHADE, true) }
        NotificationShade.onServiceConnected()
    }

    @After
    fun stop() = NotificationShade.onServiceDisconnected()

    @Suppress("DEPRECATION")
    private fun sbn(pkg: String = "browser", ongoing: Boolean = false): StatusBarNotification {
        val notification = Notification.Builder(context).setOngoing(ongoing).build()
        return StatusBarNotification(pkg, pkg, 1, null, 0, 0, 0, notification, Process.myUserHandle(), 100L)
    }

    /** Posts [sbn] as the only notification and waits out any pass it asked for. */
    private fun post(sbn: StatusBarNotification): Boolean {
        listener.shade = arrayOf(sbn)
        val returning = hider.onPosted(sbn)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return returning
    }

    @Test
    fun `a download is left alone until it is done, then hidden`() {
        repeat(5) { post(sbn(ongoing = true)) }
        assertEquals(0, listener.passes)

        val done = sbn()
        post(done)
        assertEquals(1, listener.passes)
        assertTrue(NotificationHider.isHidden(context, done.key))
    }

    @Test
    fun `our own are left alone`() {
        post(sbn(pkg = context.packageName))
        assertEquals(0, listener.passes)
    }

    @Test
    fun `one that turned ongoing while hidden is back to stay`() {
        val download = sbn(ongoing = true)
        post(sbn())
        assertTrue(NotificationHider.isHidden(context, download.key))

        assertTrue(post(download))
        assertEquals(2, listener.passes)
        assertFalse(NotificationHider.isHidden(context, download.key))

        assertFalse(post(download))
        assertEquals(2, listener.passes)
    }
}
