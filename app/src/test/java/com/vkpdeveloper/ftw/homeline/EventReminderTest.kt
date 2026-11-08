package com.vkpdeveloper.ftw.homeline

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EventReminderTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `remind me in 10 min arms one alarm that posts the event as a notification`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val now = System.currentTimeMillis()
        val dentist = EventLine(7, "Dentist", now + 40 * 60_000, now + 70 * 60_000, "")

        val at = EventReminder.schedule(context, dentist, now)
        EventReminder.schedule(context, dentist, now) // asking again moves it, never stacks

        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        assertEquals(now + EventReminder.DELAY_MS, at)
        assertEquals(1, alarms.scheduledAlarms.size)
        val alarm = alarms.nextScheduledAlarm!!
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(at, alarm.triggerAtTime)

        // Fire it the way AlarmManager would.
        val fired = shadowOf(alarm.operation).savedIntent
        EventReminderReceiver().onReceive(context, Intent(fired))

        val posted = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals(1, posted.size)
        assertEquals("Dentist", posted.single().extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNotNull(posted.single().contentIntent)
    }

    @Test
    fun `never show this kind turns the kind off through Prefs, which config json mirrors`() {
        val prefs = Prefs(context)
        prefs.setLineKindOn(HomeLineKind.ORDER, false)

        assertFalse(HomeLineKind.ORDER in prefs.lineKindsOn)
        assertFalse(AppConfigStore.snapshotLiveFromPrefs(context, prefs).appearance.ordersAndRides)
    }
}
