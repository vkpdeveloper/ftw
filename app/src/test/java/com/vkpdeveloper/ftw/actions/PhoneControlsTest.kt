package com.vkpdeveloper.ftw.actions

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.assistant.AssistantToolDefinitions
import com.vkpdeveloper.ftw.assistant.AssistantTools
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilities
import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import com.vkpdeveloper.ftw.chatgpt.tools.ClockTools
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.LinkDevice
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import java.util.Calendar
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneControlsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val opened = mutableListOf<String?>()
    /** Pages this phone doesn't have. */
    private val missing = mutableSetOf<String>()
    private var onOpen: () -> Unit = {}
    private var closed = false
    private val context = object : ContextWrapper(app) {
        override fun startActivity(intent: Intent) {
            if (intent.action in missing) throw ActivityNotFoundException()
            opened += intent.action
            onOpen()
        }
    }
    private val said = mutableListOf<String>()
    private val controls = PhoneControls(context, { said += it }) { if (closed) throw ToolInputException("assistant_closed", "") }

    @Test
    fun `volume goes to a level, up and down, and says where it really is`() {
        assertEquals("Volume is at 40%.", volume("set", 40))
        assertEquals(6, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals("Volume is up to 53%.", volume("up"))
        assertEquals("Volume is down to 40%.", volume("down"))
        assertEquals("Volume is at 100%.", volume("set", 100))
        assertEquals("The volume is already all the way up.", volume("up"))
        assertEquals("Volume is at 0%.", volume("set", 0))
        assertEquals("The volume is already all the way down.", volume("down"))
        assertEquals("invalid_argument", code { volume("set") })
    }

    @Test
    fun `mute and back`() {
        volume("set", 40)
        assertEquals("The sound is off.", volume("mute"))
        assertEquals("The sound is back on, at 40%.", volume("unmute"))
    }

    @Test
    fun `do not disturb switches, or asks for the access it lacks`() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val failed = JSONObject().put("ok", false).put("error", JSONObject().put("code", code { dnd(true) }))
        assertEquals(Capability.DND_ACCESS, BlockedCapabilities.from(failed)?.capability)
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        assertEquals("Do Not Disturb is on.", dnd(true))
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, manager.currentInterruptionFilter)
        assertEquals("Do Not Disturb is off.", dnd(false))
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, manager.currentInterruptionFilter)
        // Deep mode is ended on home only, never by a side door.
        Prefs(app).deepModeActive = true
        assertEquals("end_on_home", code { dnd(false) })
    }

    @Test
    @Config(shadows = [DndOfOthers::class])
    fun `do not disturb that somebody else turned on is not said to be off`() {
        val asked = runBlocking { controls.doNotDisturb(JSONObject().put("enabled", false)) } as ActionResult.Choose
        assertEquals("Something else turned Do Not Disturb on, so I can't turn it off. Do you want me to open its settings?", asked.prompt)
        assertEquals(emptyList<String?>(), opened)
        runBlocking { asked.options.single().run() }
        assertEquals(listOf<String?>("android.settings.ZEN_MODE_SETTINGS"), opened)
    }

    /** Android 15 and later: turning it off only ends an app's own rule. */
    @Implements(NotificationManager::class)
    class DndOfOthers {
        @Implementation fun isNotificationPolicyAccessGranted() = true
        @Implementation fun setInterruptionFilter(filter: Int) = Unit
        @Implementation fun getCurrentInterruptionFilter() = NotificationManager.INTERRUPTION_FILTER_PRIORITY
    }

    @Test
    fun `an alarm that is ringing is stopped, not the one after it`() = runBlocking {
        // Tomorrow's is what Android calls the next alarm by now.
        setAlarm(hour = 7, minute = 5)
        ring(true)
        onOpen = {
            // The clock app may cover the assistant from here on.
            assertEquals(listOf("Okay, turning it off."), said)
            if (opened.last() == AlarmClock.ACTION_DISMISS_ALARM) ring(false)
        }
        val done = controls.turnOffAlarm(JSONObject()) as ActionResult.Done
        assertEquals("Okay, it's off.", done.data.getString("message"))
        assertEquals(listOf<String?>(AlarmClock.ACTION_DISMISS_TIMER, AlarmClock.ACTION_DISMISS_ALARM), opened)
        // A timer that is over: no alarm is touched.
        opened.clear()
        ring(true)
        onOpen = { ring(false) }
        controls.turnOffAlarm(JSONObject())
        assertEquals(listOf<String?>(AlarmClock.ACTION_DISMISS_TIMER), opened)
    }

    @Test
    fun `an alarm turned off by mistake is set again`() = runBlocking {
        val tomorrow = setAlarm(hour = 7, minute = 5)
        val at = alarms.nextAlarmClock.triggerTime
        // Another app rings, so the clock app takes tomorrow's for the next one.
        ring(true)
        onOpen = {
            when (opened.last()) {
                AlarmClock.ACTION_DISMISS_ALARM -> alarms.cancel(tomorrow)
                AlarmClock.ACTION_SET_ALARM -> setAlarm(hour = 7, minute = 5)
            }
        }
        val error = runCatching { controls.turnOffAlarm(JSONObject()) }.exceptionOrNull() as ToolInputException
        assertEquals("Another app is ringing. Your 7:05 AM alarm is still set.", error.message)
        assertEquals(at, alarms.nextAlarmClock.triggerTime)
        assertEquals(null, ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `an alarm turned off by mistake is set again after the clock app closed the bar`() = runBlocking {
        val tomorrow = setAlarm(hour = 7, minute = 5)
        val at = alarms.nextAlarmClock.triggerTime
        ring(true)
        val request = launch(start = CoroutineStart.LAZY) { controls.turnOffAlarm(JSONObject()) }
        onOpen = {
            when (opened.last()) {
                AlarmClock.ACTION_DISMISS_ALARM -> {
                    alarms.cancel(tomorrow)
                    closed = true
                    request.cancel()
                }
                AlarmClock.ACTION_SET_ALARM -> setAlarm(hour = 7, minute = 5)
            }
        }
        request.join()
        assertEquals(at, alarms.nextAlarmClock.triggerTime)
        assertEquals(
            "Another app is ringing. Your 7:05 AM alarm is still set.",
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun `an alarm turned off as its time comes is told, and not set for a day later`() = runBlocking {
        val soon = setAlarm(hour = 7, minute = 5)
        val at = System.currentTimeMillis() + 2_500
        alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, soon), soon)
        ring(true)
        onOpen = {
            if (opened.last() == AlarmClock.ACTION_DISMISS_ALARM) {
                alarms.cancel(soon)
                while (System.currentTimeMillis() <= at) Thread.sleep(20)
                ring(false)
            }
        }
        val error = runCatching { controls.turnOffAlarm(JSONObject()) }.exceptionOrNull() as ToolInputException
        assertTrue(error.message, error.message!!.endsWith("alarm may be off now. Check your clock app."))
        assertFalse(AlarmClock.ACTION_SET_ALARM in opened)
    }

    @Test
    fun `an alarm that couldn't be set again is never kept quiet`() = runBlocking {
        val tomorrow = setAlarm(hour = 7, minute = 5)
        ring(true)
        missing += AlarmClock.ACTION_SET_ALARM
        onOpen = { if (opened.last() == AlarmClock.ACTION_DISMISS_ALARM) alarms.cancel(tomorrow) }
        val error = runCatching { controls.turnOffAlarm(JSONObject()) }.exceptionOrNull() as ToolInputException
        assertEquals("Your 7:05 AM alarm may be off now. Check your clock app.", error.message)
    }

    @Test
    @Config(shadows = [Ringer::class])
    fun `find my phone stops without asking the clock app`() = runBlocking {
        setAlarm(hour = 7, minute = 5)
        LinkDevice.ring(app, true, "Laptop")
        assertTrue(controls.ringing())
        val done = controls.turnOffAlarm(JSONObject()) as ActionResult.Done
        assertEquals("Okay, it's off.", done.data.getString("message"))
        assertFalse(LinkDevice.ringing)
        assertEquals(emptyList<String?>(), opened)
    }

    /** Plays without a sound file. */
    @Implements(MediaPlayer::class)
    class Ringer {
        @Implementation fun setDataSource(context: Context, uri: Uri) = Unit
        @Implementation fun prepare() = Unit
        @Implementation fun start() = Unit
        @Implementation fun stop() = Unit
        @Implementation fun setLooping(on: Boolean) = Unit
        @Implementation fun setAudioAttributes(attributes: AudioAttributes) = Unit
        @Implementation fun release() = Unit
    }

    @Test
    fun `during a phone call an alarm is stopped without a word`() = runBlocking {
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        ring(true)
        onOpen = { ring(false) }
        controls.turnOffAlarm(JSONObject())
        assertEquals(listOf<String?>(AlarmClock.ACTION_DISMISS_TIMER), opened)
        assertEquals(emptyList<String>(), said)
    }

    private fun ring(on: Boolean) = shadowOf(audio).setActivePlaybackConfigurationsFor(
        if (on) listOf(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()) else emptyList(),
    )

    @Test
    fun `the next alarm is named, turned off after a yes, and checked`() = runBlocking {
        assertEquals("alarm_not_found", code { controls.turnOffAlarm(JSONObject()) })
        val alarm = setAlarm(hour = 7, minute = 5)
        val question = controls.turnOffAlarm(JSONObject()) as ActionResult.Choose
        assertEquals("Do you want me to turn off your 7:05 AM alarm?", question.prompt)
        assertTrue(opened.isEmpty())
        onOpen = { alarms.cancel(alarm) }
        val done = question.options.single().run() as ActionResult.Done
        assertEquals("Okay, your 7:05 AM alarm won't ring.", done.data.getString("message"))
        assertEquals(listOf("Okay, turning it off."), said)
        assertEquals(listOf<String?>(AlarmClock.ACTION_DISMISS_ALARM), opened)
    }

    @Test
    fun `an alarm that is still set is never called off`() = runBlocking {
        setAlarm(hour = 7, minute = 5)
        val question = controls.turnOffAlarm(JSONObject()) as ActionResult.Choose
        val error = runCatching { question.options.single().run() }.exceptionOrNull() as ToolInputException
        assertEquals("alarm_still_set", error.code)
    }

    @Test
    fun `an earlier alarm set in the meantime doesn't mean this one is off`() = runBlocking {
        setAlarm(hour = 7, minute = 5)
        val question = controls.turnOffAlarm(JSONObject()) as ActionResult.Choose
        val earlier = PendingIntent.getActivity(app, 2, Intent("ring earlier"), PendingIntent.FLAG_IMMUTABLE)
        onOpen = { alarms.setAlarmClock(AlarmManager.AlarmClockInfo(alarms.nextAlarmClock.triggerTime - 60_000, earlier), earlier) }
        val error = runCatching { question.options.single().run() }.exceptionOrNull() as ToolInputException
        assertEquals("alarm_still_set", error.code)
    }

    @Test
    fun `settings pages open, or the nearest page this phone has`() {
        PhoneControls.pages.forEach { (name, page) ->
            assertEquals("Opening ${page.label}.", settings(name))
            assertEquals(page.actions.first(), opened.last())
        }
        missing += "android.settings.TETHER_SETTINGS"
        settings("hotspot")
        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, opened.last())
        missing += Settings.ACTION_DISPLAY_SETTINGS
        assertEquals("I can't open display settings directly, so here are your settings.", settings("display"))
        missing += Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
        assertEquals("settings_unavailable", code { settings("developer") })
        assertEquals("invalid_argument", code { settings("nope") })
    }

    @Test
    fun `clock pages and recent calls open, and closing the bar stops them`() {
        assertEquals("Here are your alarms.", controls.showClock(JSONObject().put("page", "alarms")))
        assertEquals("Here are your timers. You can stop them here.", controls.showClock(JSONObject().put("page", "timers")))
        assertEquals("Here are your recent calls. Tap the one you want.", controls.recentCalls(JSONObject()))
        // Redial only shows the calls: nothing is dialled.
        assertEquals(Intent.ACTION_VIEW, opened.last())
        closed = true
        opened.clear()
        listOf<() -> Any>({ volume("up") }, { settings("sound") }, { controls.recentCalls(JSONObject()) }).forEach {
            assertEquals("assistant_closed", code(it))
        }
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `alarms and timers are said like a person would`() {
        fun say(request: ClockRequest) = ClockTools.handOff(context, request).getString("message")
        assertEquals("Setting an alarm for 7:05 AM.", say(ClockRequest.Alarm(7, 5, null)))
        assertEquals("Setting an alarm for 12:00 PM.", say(ClockRequest.Alarm(12, 0, null)))
        assertEquals("Starting a timer for 1 hour 30 minutes.", say(ClockRequest.Timer(5400, null)))
        assertEquals("Starting a timer for 1 minute.", say(ClockRequest.Timer(60, null)))
    }

    @Test
    fun `every tool offered to the model is wired up`() = runBlocking {
        val tools = AssistantTools(context) { true }
        AssistantToolDefinitions.definitions.keys.forEach { name ->
            val output = tools.execute(name, JSONObject())
            assertNotEquals("$name: $output", "tool_failed", output.optJSONObject("error")?.optString("code"))
        }
    }

    private fun volume(action: String, percent: Int? = null) =
        controls.volume(JSONObject().put("action", action).put("percent", percent ?: JSONObject.NULL))

    private fun dnd(on: Boolean) = runBlocking {
        (controls.doNotDisturb(JSONObject().put("enabled", on)) as ActionResult.Done).data.getString("message")
    }

    private fun settings(page: String) = controls.openSettings(JSONObject().put("page", page))

    private inline fun code(run: () -> Any): String = (runCatching(run).exceptionOrNull() as ToolInputException).code

    private fun setAlarm(hour: Int, minute: Int): PendingIntent {
        val clock = ComponentName(app.packageName, "Clock")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(clock)
            addIntentFilterForActivity(clock, IntentFilter(AlarmClock.ACTION_DISMISS_ALARM).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        }
        val at = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        val pending = PendingIntent.getActivity(app, 1, Intent("ring"), PendingIntent.FLAG_IMMUTABLE)
        alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, pending), pending)
        return pending
    }
}
