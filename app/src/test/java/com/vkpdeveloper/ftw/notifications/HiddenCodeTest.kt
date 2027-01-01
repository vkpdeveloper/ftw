package com.vkpdeveloper.ftw.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.otp.DefaultSmsApp
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNotificationListenerService
import org.robolectric.shadows.ShadowTelephony.ShadowSms
import org.robolectric.util.ReflectionHelpers

/** When [NotificationHider] looks for a code in a hidden text, and when it rests. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [HiddenCodeTest.Phone::class])
class HiddenCodeTest {
    class Listener : NotificationListenerService()

    /** Android's side: what it keeps hidden, and what it was asked. */
    @Implements(NotificationListenerService::class)
    class Phone : ShadowNotificationListenerService() {
        @Volatile var hidden = emptyArray<StatusBarNotification>()
        val looks = AtomicInteger()
        val snoozes = mutableListOf<Pair<String, Long>>()

        @Implementation
        fun getSnoozedNotifications(): Array<StatusBarNotification> = hidden.also { looks.incrementAndGet() }

        @Implementation
        fun snoozeNotification(key: String, durationMs: Long) {
            snoozes += key to durationMs
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val listener = Robolectric.buildService(Listener::class.java).create().get()
    private val phone: Phone = Shadow.extract(listener)
    private val hider = NotificationHider(listener)
    private val plain = text("On my way")
    private val code = text("Your OTP is 551902.")

    @Before
    fun hideAText() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_SMS)
        ShadowSms.setDefaultSmsPackage(SMS_APP)
        // It keeps its answer for a minute, which could still be another test's.
        ReflectionHelpers.setStaticField(DefaultSmsApp::class.java, "readAt", Long.MIN_VALUE)
        context.getSharedPreferences("com.vkpdeveloper.ftw", 0).edit { putBoolean(Prefs.NOTIFICATIONS_ONLY_IN_SHADE, true) }
        context.getSharedPreferences("dnd_hidden_notifications", 0).edit {
            putLong(plain.key, System.currentTimeMillis() + ShadeHiding.HIDE_MS)
        }
        NotificationShade.onServiceConnected()
        phone.hidden = arrayOf(plain)
        hider.onConnected()
    }

    @After
    fun stop() {
        hider.onDisconnected()
        NotificationShade.onServiceDisconnected()
    }

    @Suppress("DEPRECATION")
    private fun text(body: String): StatusBarNotification {
        val notification = Notification.Builder(context).setContentTitle("AD-HDFCBK-S").setContentText(body).build()
        return StatusBarNotification(SMS_APP, SMS_APP, 1, null, 0, 0, 0, notification, Process.myUserHandle(), 100L)
    }

    private fun turnScreen(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(on)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** A look runs on a real thread. This waits for it without moving the phone's clock. */
    private fun waitFor(done: () -> Boolean) {
        repeat(2_000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(5)
        }
        error("still waiting after ${phone.looks} looks and ${phone.snoozes}")
    }

    @Test
    fun `rests while the screen is off and looks at once when it turns on`() {
        pass(seconds = 5)
        waitFor { phone.looks.get() == 1 }

        turnScreen(on = false)
        phone.hidden = arrayOf(code)
        pass(seconds = 60)
        assertEquals(emptyList<Pair<String, Long>>(), phone.snoozes)

        turnScreen(on = true)
        waitFor { phone.snoozes.isNotEmpty() }
        assertEquals(listOf(code.key to 500L), phone.snoozes)
        assertEquals(2, phone.looks.get())
    }

    @Test
    fun `a text just saved is looked at before the next turn`() {
        phone.hidden = arrayOf(code)
        context.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)
        pass(seconds = 2)
        waitFor { phone.snoozes.isNotEmpty() }
        assertEquals(1, phone.looks.get())
    }

    @Test
    fun `stops watching once no text is hidden`() {
        phone.hidden = emptyArray()
        pass(seconds = 5)
        waitFor { shadowOf(context.contentResolver).getContentObservers(Telephony.Sms.CONTENT_URI).isEmpty() }

        pass(seconds = 60)
        turnScreen(on = false)
        turnScreen(on = true)
        assertEquals(1, phone.looks.get())
    }

    private companion object {
        const val SMS_APP = "com.sms"
    }
}
