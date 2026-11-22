package com.vkpdeveloper.ftw.notifications

import android.app.Application
import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NotifiedAppsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Suppress("DEPRECATION")
    private fun sbn(pkg: String, id: Int, postTime: Long, ongoing: Boolean = false): StatusBarNotification {
        val notification = Notification.Builder(context).setOngoing(ongoing).build()
        return StatusBarNotification(pkg, pkg, id, null, 0, 0, 0, notification, Process.myUserHandle(), postTime)
    }

    @Test
    fun `a removal falls back to the package's next newest without asking the system`() {
        NotifiedApps.onConnected(arrayOf(sbn("chat", 1, 100)), OWN)
        NotifiedApps.onPosted(sbn("chat", 2, 200), OWN)
        NotifiedApps.onPosted(sbn("mail", 3, 300), OWN)
        assertEquals(mapOf("chat" to 200L, "mail" to 300L), NotifiedApps.packages.value)

        NotifiedApps.onRemoved(sbn("chat", 2, 200))
        assertEquals(mapOf("chat" to 100L, "mail" to 300L), NotifiedApps.packages.value)

        NotifiedApps.onRemoved(sbn("chat", 1, 100))
        assertEquals(mapOf("mail" to 300L), NotifiedApps.packages.value)
    }

    @Test
    fun `an update that turns ongoing stops counting`() {
        NotifiedApps.onConnected(arrayOf(sbn("maps", 1, 100)), OWN)
        NotifiedApps.onPosted(sbn("maps", 1, 150, ongoing = true), OWN)
        assertEquals(emptyMap<String, Long>(), NotifiedApps.packages.value)
    }

    private companion object {
        const val OWN = "com.vkpdeveloper.ftw"
    }
}
