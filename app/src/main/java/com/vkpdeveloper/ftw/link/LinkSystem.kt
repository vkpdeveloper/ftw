package com.vkpdeveloper.ftw.link

import android.app.KeyguardManager
import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import com.vkpdeveloper.ftw.chatgpt.tools.ClockTools
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * `system` and `clock`: what the computer's bar runs on the phone straight
 * away, with no model in between. `system.run` is the drawer's own system
 * commands ([SystemCommandHelper]), the same ones Ponshi may run, and
 * `clock.set` hands an alarm or timer to the Clock app the way Ponshi does
 * ([ClockTools]). Both sit with Battery, ringer, volume and Find my phone in
 * a computer's access, next to `dnd.set` and `ringer.set`.
 *
 * Nothing here asks on the phone: the person pressed Enter on the computer.
 * A grant that is missing comes back as `denied` naming the phone's own
 * setting, and the phone opens no settings page by itself.
 */
object LinkSystem {
    const val FEATURE = "system"
    const val CLOCK_FEATURE = "clock"

    val REQUESTS = setOf("system.run", "clock.set")

    const val ACCESSIBILITY_OFF = "Turn on \"CalmOS: lock and app limits\" in the phone's Settings > Accessibility"
    private const val LOCKED = "Unlock the phone to open it"

    /** A `system.run` command, by its wire name. [helperId] is the drawer's command it runs. */
    enum class Command(val wire: String, val helperId: String, val done: String) {
        TORCH_ON("torch_on", SystemCommandHelper.ID_TORCH, "Torch on"),
        TORCH_OFF("torch_off", SystemCommandHelper.ID_TORCH, "Torch off"),
        TORCH_TOGGLE("torch_toggle", SystemCommandHelper.ID_TORCH, ""),
        LOCK("lock", SystemCommandHelper.ID_LOCK, "Locked the phone"),
        SCREENSHOT("screenshot", SystemCommandHelper.ID_SCREENSHOT, "Took a screenshot"),
        NOTIFICATIONS("notifications", SystemCommandHelper.ID_NOTIFICATIONS, "Opened notifications on the phone"),
        QUICK_SETTINGS("quick_settings", SystemCommandHelper.ID_QUICK_SETTINGS, "Opened quick settings on the phone"),
        RECENTS("recents", SystemCommandHelper.ID_RECENTS, "Opened recent apps on the phone"),
        WIFI_PANEL("wifi_panel", SystemCommandHelper.ID_WIFI_PANEL, "Opened Wi-Fi on the phone"),
        BLUETOOTH_PANEL("bluetooth_panel", SystemCommandHelper.ID_BT_PANEL, "Opened Bluetooth on the phone"),
        INTERNET_PANEL("internet_panel", SystemCommandHelper.ID_INTERNET_PANEL, "Opened Internet on the phone"),
        VOLUME_PANEL("volume_panel", SystemCommandHelper.ID_VOLUME_PANEL, "Opened volume on the phone"),
        ;

        val torch: Boolean get() = this == TORCH_ON || this == TORCH_OFF || this == TORCH_TOGGLE

        /** Runs through CalmOS's accessibility service. */
        val accessibility: Boolean get() = this == LOCK || this == SCREENSHOT || this == NOTIFICATIONS || this == QUICK_SETTINGS || this == RECENTS

        /** Opens a screen that would wait unseen behind the lock screen. */
        val needsUnlocked: Boolean get() = this == RECENTS || this == WIFI_PANEL || this == BLUETOOTH_PANEL || this == INTERNET_PANEL || this == VOLUME_PANEL
    }

    fun parse(name: String?): Command? = Command.entries.firstOrNull { it.wire == name }

    /** Why [command] can't run on Android [sdk], or null when it can. */
    fun tooOld(command: Command, sdk: Int): String? = when {
        (command == Command.LOCK || command == Command.SCREENSHOT) && sdk < Build.VERSION_CODES.P -> "Needs Android 9 on the phone"
        command == Command.INTERNET_PANEL && sdk < Build.VERSION_CODES.Q -> "Needs Android 10 on the phone"
        else -> null
    }

    /** The `system.run` reply. */
    suspend fun run(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        val name = m.opt("command") as? String
        val command = parse(name) ?: throw LinkError.unsupported("This phone can't run ${name ?: "that"}")
        tooOld(command, Build.VERSION.SDK_INT)?.let { throw LinkError.unsupported(it) }
        val reply = JSONObject().put("command", command.wire)
        if (command.torch) {
            val on = Torch.set(context, command)
            return reply.put("torch", on).put("message", if (on) Command.TORCH_ON.done else Command.TORCH_OFF.done)
        }
        if (command.accessibility && SystemCommandHelper.missingCapability(context, command.helperId) != null) {
            throw LinkError.denied(ACCESSIBILITY_OFF)
        }
        if (command.needsUnlocked && context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) {
            throw LinkError.failed(LOCKED)
        }
        val toClipboard = command == Command.SCREENSHOT && screenshotComes(context, connection)
        if (toClipboard) LinkScreenshots.expect(connection)
        if (!SystemCommandHelper.perform(context, command.helperId)) throw LinkError.failed("Android did not do it")
        if (command != Command.SCREENSHOT) return reply.put("message", command.done)
        return reply.put("toClipboard", toClipboard).put("message", screenshotText(context, connection, toClipboard))
    }

    /** Whether a screenshot the phone takes now reaches this computer's clipboard, the way screenshots already do. */
    private fun screenshotComes(context: Context, connection: LinkConnection): Boolean =
        PermissionStatus.isPhotosGranted(context) &&
            LinkClipboard.IMAGE_FEATURE in connection.remoteFeatures &&
            LinkPermissions.allows(context, connection.fingerprint, "file.offer", JSONObject().put("clip", true))

    private fun screenshotText(context: Context, connection: LinkConnection, toClipboard: Boolean): String = when {
        toClipboard -> "Took a screenshot. It comes to the clipboard here in a moment."
        !PermissionStatus.isPhotosGranted(context) -> "Took a screenshot. It stays on the phone until CalmOS has photo access there."
        LinkClipboard.IMAGE_FEATURE !in connection.remoteFeatures -> "Took a screenshot. It stays on the phone."
        else -> "Took a screenshot. It stays on the phone because Clipboard is off for this computer there."
    }

    /**
     * `clock.set`: an alarm at [hour]:[minute] or in `inMinutes`, or a timer of
     * `seconds`, each with an optional `label`. Throws `failed` for anything else.
     */
    internal fun parseClock(m: JSONObject, now: Calendar = Calendar.getInstance()): ClockRequest {
        val label = (m.opt("label") as? String)?.trim()?.take(MAX_LABEL)?.ifEmpty { null }
        return when (val kind = m.opt("kind") as? String) {
            "alarm" -> if (m.has("inMinutes")) {
                val at = (now.clone() as Calendar).apply { add(Calendar.MINUTE, whole(m, "inMinutes", 1, ClockRequest.MAX_ALARM_MINUTES)) }
                ClockRequest.Alarm(at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE), label)
            } else {
                ClockRequest.Alarm(whole(m, "hour", 0, 23), whole(m, "minute", 0, 59), label)
            }
            "timer" -> ClockRequest.Timer(whole(m, "seconds", 1, MAX_TIMER_SECONDS), label)
            else -> throw LinkError.unsupported("This phone can't set ${kind ?: "that"}")
        }
    }

    private fun whole(m: JSONObject, key: String, min: Int, max: Int): Int {
        val value = (m.opt(key) as? Number)?.toDouble() ?: throw LinkError.failed("Missing $key")
        if (value % 1.0 != 0.0 || value < min || value > max) throw LinkError.failed("$key must be a whole number from $min to $max")
        return value.toInt()
    }

    /** The `clock.set` reply, once the Clock app has the alarm or timer. */
    fun clock(context: Context, m: JSONObject): JSONObject {
        val request = parseClock(m)
        try {
            ClockTools.handOff(context, request)
        } catch (e: IllegalArgumentException) {
            // ClockTools' own errors are plain words already ("No Clock app can handle this request.").
            throw LinkError.failed(e.message ?: "The phone's Clock app did not take it")
        }
        val reply = JSONObject().put("handedOff", true)
        request.label?.let { reply.put("label", it) }
        return when (request) {
            is ClockRequest.Alarm -> reply.put("kind", "alarm").put("hour", request.hour).put("minute", request.minute)
                .put("message", "Alarm for ${alarmText(request.hour, request.minute, DateFormat.is24HourFormat(context))} handed to the phone's Clock app")
            is ClockRequest.Timer -> reply.put("kind", "timer").put("seconds", request.seconds)
                .put("message", "Timer for ${durationText(request.seconds)} handed to the phone's Clock app")
        }
    }

    /** "7:05 AM", or "07:05" on a phone set to 24-hour time. */
    fun alarmText(hour: Int, minute: Int, h24: Boolean): String =
        if (h24) String.format(Locale.US, "%02d:%02d", hour, minute)
        else String.format(Locale.US, "%d:%02d %s", (hour + 11) % 12 + 1, minute, if (hour < 12) "AM" else "PM")

    /** "10 minutes", "1 hour 30 minutes", "45 seconds": a timer's length. */
    fun durationText(seconds: Int): String {
        fun part(count: Int, unit: String) = if (count == 1) "1 $unit" else "$count ${unit}s"
        val hours = seconds / 3600
        val minutes = seconds % 3600 / 60
        val rest = seconds % 60
        return listOfNotNull(
            part(hours, "hour").takeIf { hours > 0 },
            part(minutes, "minute").takeIf { minutes > 0 },
            part(rest, "second").takeIf { rest > 0 },
        ).joinToString(" ")
    }

    private const val MAX_LABEL = 120
    private const val MAX_TIMER_SECONDS = 86_400

    /**
     * The torch through [CameraManager], which needs no permission. Android
     * reports its state to a callback, registered once on first use, so
     * toggling knows whether it is on even when another app turned it on.
     */
    private object Torch {
        private val states = ConcurrentHashMap<String, Boolean>()
        @Volatile private var callback: CameraManager.TorchCallback? = null

        /** Sets the torch for [command]; whether it is on now. */
        suspend fun set(context: Context, command: Command): Boolean {
            val manager = context.getSystemService(CameraManager::class.java) ?: throw LinkError.unsupported("This phone has no torch")
            val id = try {
                manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            } catch (e: CameraAccessException) {
                null
            } ?: throw LinkError.unsupported("This phone has no torch")
            watch(manager)
            val on = when (command) {
                Command.TORCH_ON -> true
                Command.TORCH_OFF -> false
                else -> !(known(id) ?: false)
            }
            try {
                manager.setTorchMode(id, on)
            } catch (e: CameraAccessException) {
                throw LinkError.busy("The phone's camera is in use, so the torch can't change")
            } catch (e: IllegalArgumentException) {
                throw LinkError.unsupported("This phone has no torch")
            }
            states[id] = on
            return on
        }

        /** The torch's state as Android last reported it, waiting a moment for the first report. */
        private suspend fun known(id: String): Boolean? {
            repeat(10) {
                states[id]?.let { return it }
                delay(50)
            }
            return states[id]
        }

        @Synchronized
        private fun watch(manager: CameraManager) {
            if (callback != null) return
            val watcher = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    states[cameraId] = enabled
                }

                override fun onTorchModeUnavailable(cameraId: String) {
                    states.remove(cameraId)
                }
            }
            runCatching { manager.registerTorchCallback(watcher, Handler(Looper.getMainLooper())) }.onSuccess { callback = watcher }
        }
    }
}
