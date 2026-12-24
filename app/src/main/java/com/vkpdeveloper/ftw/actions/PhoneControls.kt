package com.vkpdeveloper.ftw.actions

import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.Toast
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilities
import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import com.vkpdeveloper.ftw.chatgpt.tools.ClockTools
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalInt
import com.vkpdeveloper.ftw.chatgpt.tools.requiredBoolean
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.link.HeadsetCalls
import com.vkpdeveloper.ftw.link.LinkDevice
import com.vkpdeveloper.ftw.link.LinkDnd
import com.vkpdeveloper.ftw.link.LinkSystem
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The phone's own volume, Do Not Disturb, clock and settings pages. Each call
 * answers with what happened, in words to say aloud. [requireOpen] throws once
 * the assistant is closed.
 */
internal class PhoneControls(
    private val context: Context,
    /** Says a line and returns once it has been heard. */
    private val announce: suspend (String) -> Unit = {},
    private val requireOpen: () -> Unit,
) {

    fun volume(args: JSONObject): String {
        ToolInput.requireOnlyKeys(args, "action", "percent")
        val action = args.requiredString("action", 10)
        val percent = args.optionalInt("percent", 0, 100)
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.isVolumeFixed) throw ToolInputException("volume_fixed", "This phone's volume can't be changed.")
        requireOpen()
        return when (action) {
            "up", "down" -> {
                val step = if (action == "up") VOLUME_STEP else -VOLUME_STEP
                val (was, now) = change(step = step)
                when {
                    was != now -> "Volume is ${if (now > was) "up" else "down"} to $now%."
                    now == 100 -> "The volume is already all the way up."
                    now == 0 -> "The volume is already all the way down."
                    else -> "The volume stayed at $now%."
                }
            }
            "set" -> {
                val wanted = percent ?: throw ToolInputException("invalid_argument", "Give a percent from 0 to 100.")
                val range = change(step = 0).range
                val level = range.first + ((range.last - range.first) * wanted / 100f).roundToInt()
                val after = change(level = level)
                // The phone has fewer steps than percents, so its nearest one is what was asked for.
                "Volume is at ${if (after.level == level) wanted else after.now}%."
            }
            "mute" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                if (!audio.isStreamMute(AudioManager.STREAM_MUSIC) && change(step = 0).now > 0)
                    throw ToolInputException("volume_unchanged", "I couldn't mute the sound.")
                "The sound is off."
            }
            "unmute" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                val now = change(step = 0).now
                if (now == 0) "The volume is at 0%. Ask me to turn it up." else "The sound is back on, at $now%."
            }
            else -> throw ToolInputException("invalid_argument", "Choose up, down, set, mute or unmute.")
        }
    }

    /** Volume before and after, in percent, with the phone's own [level] and [range]. */
    private data class Volume(val was: Int, val now: Int, val level: Int, val range: IntRange)

    private fun change(step: Int = 0, level: Int? = null): Volume {
        val result = LinkDevice.volume(context, step, level)
        val range = result.getInt("min")..result.getInt("max")
        fun percent(key: String) = (result.getInt(key) - range.first) * 100 / maxOf(1, range.last - range.first)
        return Volume(percent("was"), percent("level"), result.getInt("level"), range)
    }

    suspend fun doNotDisturb(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "enabled")
        val enabled = args.requiredBoolean("enabled")
        if (!enabled && DeepModeManager.isActive(context))
            throw ToolInputException("end_on_home", "Deep mode keeps Do Not Disturb on. To end it, hold End on home.")
        if (!PermissionStatus.isDndAccessGranted(context))
            throw ToolInputException(BlockedCapabilities.DND_PERMISSION, "I need Do Not Disturb access to switch it for you.")
        requireOpen()
        LinkDevice.setDnd(context, enabled)
        // From Android 15 an app can only end what it turned on itself, and isn't told when it couldn't.
        if (!enabled && !within(DND_WAIT_MS) { !LinkDnd.dndOn(context) }) {
            // Asked rather than just opened: the page would cover this before it was read or heard.
            return ActionResult.Choose(
                "Something else turned Do Not Disturb on, so I can't turn it off. Do you want me to open its settings?",
                listOf(ActionResult.Choose.Option("Open settings") {
                    withContext(Dispatchers.Main.immediate) {
                        requireOpen()
                        announce("Okay, opening them.")
                        done(openSettings(JSONObject().put("page", "do_not_disturb")))
                    }
                }),
            )
        }
        return done("Do Not Disturb is ${if (enabled) "on" else "off"}.")
    }

    private fun done(words: String) = ActionResult.Done(JSONObject().put("message", words))

    /** Whether [so] comes true within [ms]: other apps and Android itself take a moment. */
    private suspend fun within(ms: Long, so: () -> Boolean): Boolean =
        withTimeoutOrNull(ms) {
            while (!so()) delay(CHECK_MS)
            true
        } ?: false

    /** Asks about the next alarm by its time: clock apps don't say what else is set. */
    suspend fun turnOffAlarm(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args)
        if (ringing()) return stopRinging()
        val alarms = context.getSystemService(AlarmManager::class.java)
        val next = alarms.nextAlarmClock ?: throw ToolInputException(
            "alarm_not_found",
            // Before Android 8 nothing tells whether one is ringing.
            "I don't see any alarm set." + if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) " If one is ringing, stop it in your clock app." else "",
        )
        // The alarm's own app, so another clock app isn't asked to turn off one of its own.
        val owner = next.showIntent?.creatorPackage
        val dismiss = Intent(AlarmClock.ACTION_DISMISS_ALARM)
            .putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
            .setPackage(owner)
        if (owner == null || dismiss.resolveActivity(context.packageManager) == null)
            throw ToolInputException("clock_unavailable", "Your next alarm can only be turned off in the app that set it.")
        val alarm = alarmName(next.triggerTime)
        return ActionResult.Choose(
            "Do you want me to turn off your $alarm?",
            listOf(ActionResult.Choose.Option("Turn off") {
                withContext(Dispatchers.Main.immediate) {
                    requireOpen()
                    // Said first: the clock app comes in front, which would cut the words off.
                    announce("Okay, turning it off.")
                    requireOpen()
                    if (alarms.nextAlarmClock?.triggerTime != next.triggerTime)
                        throw ToolInputException("alarm_changed", "Your next alarm just changed. Ask me again.")
                    open(dismiss)
                }
                // The clock app reports nothing back, so look at the alarm itself. An earlier one says nothing about it.
                if (!within(CLOCK_WAIT_MS) { (alarms.nextAlarmClock?.triggerTime ?: Long.MAX_VALUE) > next.triggerTime })
                    throw ToolInputException("alarm_still_set", "Your $alarm still looks set. Check it in your clock app.")
                done("Okay, your $alarm won't ring.")
            }),
        )
    }

    /**
     * Says [words] before something the user asked for outright. During a phone
     * call nothing is said, and it still happens.
     */
    suspend fun sayFirst(words: String) {
        val mode = context.getSystemService(AudioManager::class.java).mode
        if (mode == AudioManager.MODE_RINGTONE || !HeadsetCalls.calling(mode)) announce(words)
    }

    /** An alarm, a timer or "Find my phone" is going off right now. */
    fun ringing() = LinkDevice.ringing || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
            .any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    /**
     * What rings now is no longer the next alarm: that one is tomorrow's. A
     * timer rings the same way, so timers go first: clock apps only stop those
     * that are over.
     */
    private suspend fun stopRinging(): ActionResult {
        if (LinkDevice.ringing) {
            LinkDevice.stopRing(context)
            return done("Okay, it's off.")
        }
        // Said first: some clock apps come in front, which would cut the words off.
        sayFirst("Okay, turning it off.")
        withContext(Dispatchers.Main.immediate) {
            requireOpen()
            open(Intent(AlarmClock.ACTION_DISMISS_TIMER))
        }
        if (within(RINGING_WAIT_MS) { !ringing() }) return done("Okay, it's off.")
        requireOpen()
        val request = currentCoroutineContext()
        // The clock app can cover the bar, which ends the request. An alarm lost by then still has to come back.
        val problem = withContext(NonCancellable) {
            stopAlarm()?.also {
                if (!request.isActive)
                    withContext(Dispatchers.Main.immediate) { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
            }
        }
        request.ensureActive()
        return if (problem == null) done("Okay, it's off.") else throw ToolInputException("alarm_still_ringing", problem)
    }

    /**
     * Clock apps take "the next alarm" for the one that rings, or for one still
     * to come when the sound is another app's. Nothing tells which it will be,
     * so an alarm turned off that way is set again. Returns what went wrong,
     * short enough for the two lines a toast has.
     */
    private suspend fun stopAlarm(): String? {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val next = alarms.nextAlarmClock?.triggerTime?.takeIf { it > System.currentTimeMillis() }
        fun lost() = next != null && (alarms.nextAlarmClock?.triggerTime ?: Long.MAX_VALUE) > next
        withContext(Dispatchers.Main.immediate) {
            open(Intent(AlarmClock.ACTION_DISMISS_ALARM).putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT))
        }
        val stopped = within(RINGING_WAIT_MS) { !ringing() }
        val stillRinging = "It's still ringing. You can stop it in your clock app."
        if (next == null || !within(LOST_WAIT_MS, ::lost)) return if (stopped) null else stillRinging
        val alarm = alarmName(next)
        val maybeOff = "Your $alarm may be off now. Check your clock app."
        // Its time came meanwhile: it rings now, or it is lost. Set again, it would ring a day late.
        if (next <= System.currentTimeMillis()) return if (ringing()) stillRinging else maybeOff
        setAgain(next)
        return when {
            !within(CLOCK_WAIT_MS) { !lost() } -> maybeOff
            stopped -> null
            else -> "Another app is ringing. Your $alarm is still set."
        }
    }

    private suspend fun setAgain(at: Long) {
        // Clock apps are only told the time, so one further off would ring a day early.
        if (at - System.currentTimeMillis() > DAY_MS) return
        val time = Calendar.getInstance().apply { timeInMillis = at }
        withContext(Dispatchers.Main.immediate) {
            try {
                ClockTools.handOff(context, ClockRequest.Alarm(time.get(Calendar.HOUR_OF_DAY), time.get(Calendar.MINUTE), null))
            } catch (_: ToolInputException) {
                // Still lost, which is what the user is told then.
            }
        }
    }

    /** "7:05 AM alarm", with the day when it is more than a day away. */
    private fun alarmName(at: Long): String {
        val time = Calendar.getInstance().apply { timeInMillis = at }
        val clock = LinkSystem.alarmText(time.get(Calendar.HOUR_OF_DAY), time.get(Calendar.MINUTE), DateFormat.is24HourFormat(context))
        val day = if (at - System.currentTimeMillis() > DAY_MS) SimpleDateFormat("EEEE", Locale.ENGLISH).format(Date(at)) + " " else ""
        return "$day$clock alarm"
    }

    fun showClock(args: JSONObject): String {
        ToolInput.requireOnlyKeys(args, "page")
        val page = args.requiredString("page", 10)
        val (action, words) = when (page) {
            "alarms" -> AlarmClock.ACTION_SHOW_ALARMS to "Here are your alarms."
            "timers" -> SHOW_TIMERS to "Here are your timers. You can stop them here."
            else -> throw ToolInputException("invalid_argument", "Choose alarms or timers.")
        }
        requireOpen()
        if (!open(Intent(action))) throw ToolInputException("clock_unavailable", "Your clock app can't show your $page from here.")
        return words
    }

    /** Redial without reading the call history: the phone app shows it. */
    fun recentCalls(args: JSONObject): String {
        ToolInput.requireOnlyKeys(args)
        requireOpen()
        if (open(Intent(Intent.ACTION_VIEW).setType(CallLog.Calls.CONTENT_TYPE)))
            return "Here are your recent calls. Tap the one you want."
        if (open(Intent(Intent.ACTION_DIAL))) return "Here's your phone app. Your recent calls are in there."
        throw ToolInputException("calls_unavailable", "This device can't make calls.")
    }

    fun openSettings(args: JSONObject): String {
        ToolInput.requireOnlyKeys(args, "page")
        val name = args.requiredString("page", 30)
        val page = pages[name] ?: throw ToolInputException("invalid_argument", "That settings page isn't available.")
        requireOpen()
        if (page.actions.any { open(Intent(it)) }) return "Opening ${page.label}."
        if (name == "developer")
            throw ToolInputException("settings_unavailable", "Developer options are off. Turn them on in your phone's settings first.")
        if (open(Intent(Settings.ACTION_SETTINGS))) return "I can't open ${page.label} directly, so here are your settings."
        throw ToolInputException("settings_unavailable", "I couldn't open your phone's settings.")
    }

    /** False when nothing here takes [intent], or its app keeps it to itself. */
    private fun open(intent: Intent): Boolean =
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }

    /** [actions] in the order to try: phones don't all have the first. */
    class Page(val label: String, vararg val actions: String)

    companion object {
        val pages = linkedMapOf(
            "general" to Page("your settings", Settings.ACTION_SETTINGS),
            "display" to Page("display settings", Settings.ACTION_DISPLAY_SETTINGS),
            "sound" to Page("sound settings", Settings.ACTION_SOUND_SETTINGS),
            "battery" to Page("battery settings", Intent.ACTION_POWER_USAGE_SUMMARY, Settings.ACTION_BATTERY_SAVER_SETTINGS),
            "location" to Page("location settings", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
            "wifi" to Page("Wi-Fi settings", Settings.ACTION_WIFI_SETTINGS),
            "bluetooth" to Page("Bluetooth settings", Settings.ACTION_BLUETOOTH_SETTINGS),
            "hotspot" to Page("hotspot settings", "android.settings.TETHER_SETTINGS", Settings.ACTION_WIRELESS_SETTINGS),
            "airplane_mode" to Page("airplane mode settings", Settings.ACTION_AIRPLANE_MODE_SETTINGS),
            "do_not_disturb" to Page("Do Not Disturb settings", "android.settings.ZEN_MODE_SETTINGS", "android.settings.ZEN_MODE_PRIORITY_SETTINGS"),
            "notification_access" to Page("notification access", Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            "developer" to Page("developer options", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        )

        /** AlarmClock.ACTION_SHOW_TIMERS, which Android 8 added. */
        private const val SHOW_TIMERS = "android.intent.action.SHOW_TIMERS"
        /** Louder by one key press is hard to hear. */
        private const val VOLUME_STEP = 2
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val CLOCK_WAIT_MS = 2_000L
        private const val RINGING_WAIT_MS = 1_500L
        private const val LOST_WAIT_MS = 500L
        private const val DND_WAIT_MS = 1_000L
        private const val CHECK_MS = 100L
    }
}
