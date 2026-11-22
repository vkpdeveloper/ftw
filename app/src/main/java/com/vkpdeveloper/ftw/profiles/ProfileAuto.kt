package com.vkpdeveloper.ftw.profiles

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar

/**
 * Runs "Switch when" rules: gathers what the phone looks like now, picks the
 * profile to be in and switches when it differs. Rechecks on every time
 * boundary (inexact alarm), Wi-Fi change, audio device change, Bluetooth
 * connect or disconnect, place enter or exit, and whenever home comes back.
 *
 * A rule never switches while the user is typing a task: the check waits
 * until typing stops.
 */
object ProfileAuto {

    private const val BLUETOOTH = "bluetooth_connected"
    private const val PLACES = "places_inside"

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var started = false
    @Volatile private var ssid: String? = null
    @Volatile private var typing = false
    @Volatile private var pending = false

    // Each watcher is registered the first time a rule needs it; main thread only.
    private var watchingWifi = false
    private var watchingAudio = false
    private var watchingUnlock = false

    /** Set by the tile's long-press: home opens the profile list. */
    private val listRequests = MutableStateFlow(0L)
    val openListRequests: StateFlow<Long> = listRequests

    fun requestList() {
        listRequests.value = System.currentTimeMillis()
    }

    /** Called once per process from [com.vkpdeveloper.ftw.FtwApp], off the main thread. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        ProfileStore.ensureLoaded(app)
        // Android drops geofences when location is switched off or app data is
        // cleared, so register them again on every start.
        runCatching { ProfileGeofences.sync(app) }
        // Registers the watchers the rules need.
        main.post { evaluate(app) }
    }

    /** A manual switch: holds the choice until a rule starts or ends. */
    fun switchManually(context: Context, id: String, source: com.vkpdeveloper.ftw.analytics.Analytics.Source) {
        val app = context.applicationContext
        com.vkpdeveloper.ftw.analytics.Analytics.use(app, com.vkpdeveloper.ftw.analytics.Analytics.Feature.PROFILE_SWITCH, source)
        val matching = ProfileRules.matching(ProfileStore.snapshot(app).profiles, conditions(app))
        ProfileStore.switchTo(app, id, auto = false)
        ProfileStore.setHold(app, matching.toSet())
    }

    fun setTyping(context: Context, value: Boolean) {
        typing = value
        if (!value && pending) {
            pending = false
            evaluate(context)
        }
    }

    /** Rules, their order or the profile list changed. */
    fun onRulesChanged(context: Context) {
        val app = context.applicationContext
        ProfileGeofences.sync(app)
        // evaluate() skips the alarm with one profile left; a deleted profile's must still go.
        schedule(app, ProfileStore.snapshot(app).profiles)
        main.post { evaluate(app) }
    }

    fun evaluate(context: Context) {
        val app = context.applicationContext
        val snap = ProfileStore.snapshot(app)
        if (!snap.multiple) return
        schedule(app, snap.profiles)
        watch(app, snap.profiles)
        if (typing) {
            pending = true
            return
        }
        val matching = ProfileRules.matching(snap.profiles, conditions(app))
        val decision = ProfileRules.decide(snap.activeId, ProfileStore.hold(app), matching)
        ProfileStore.setHold(app, decision.hold)
        if (decision.target != snap.activeId) ProfileStore.switchTo(app, decision.target, auto = true)
    }

    // ── conditions ───────────────────────────────────────────────────────────

    fun conditions(context: Context): RuleConditions {
        val now = Calendar.getInstance()
        val state = state(context)
        return RuleConditions(
            weekday = ProfileRules.isoWeekday(now),
            minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE),
            ssid = currentSsid(context),
            bluetooth = state.getStringSet(BLUETOOTH, emptySet()).orEmpty(),
            headphones = wiredHeadphones(context),
            places = state.getStringSet(PLACES, emptySet()).orEmpty(),
        )
    }

    fun setBluetooth(context: Context, address: String, connected: Boolean) =
        updateSet(context, BLUETOOTH, address, connected)

    fun setInside(context: Context, placeKey: String, inside: Boolean) =
        updateSet(context, PLACES, placeKey, inside)

    /** After a reboot nothing is connected yet and geofences are gone. */
    fun onBoot(context: Context) {
        state(context).edit { remove(BLUETOOTH).remove(PLACES) }
        evaluate(context)
    }

    private fun updateSet(context: Context, key: String, value: String, present: Boolean) {
        val state = state(context)
        val next = state.getStringSet(key, emptySet()).orEmpty().toMutableSet()
        if (present) next += value else next -= value
        state.edit { putStringSet(key, next) }
    }

    /** The Wi-Fi network name, or null when not on Wi-Fi or location access is missing. */
    fun currentSsid(context: Context): String? {
        if (!hasLocation(context)) return null
        // The watcher's name stays hidden when it was registered before location
        // was allowed, so fall back to asking Wi-Fi directly.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ssid?.let { return it }
        @Suppress("DEPRECATION")
        val info = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo
        return cleanSsid(info?.ssid)
    }

    fun hasLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun cleanSsid(raw: String?): String? =
        raw?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != WifiManager.UNKNOWN_SSID && it != "<unknown ssid>" }

    private fun wiredHeadphones(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in WIRED }
    }

    private val WIRED = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
    )

    // ── watchers ─────────────────────────────────────────────────────────────

    /**
     * Starts each watcher the first time a rule needs it. One stays on once
     * started, until the process ends: a rule removed later only makes it
     * recheck for nothing.
     */
    private fun watch(context: Context, profiles: List<Profile>) {
        val rules = profiles.filterNot { it.isPersonal }.flatMap { it.switchWhen }
        if (rules.isEmpty()) return
        if (!watchingWifi && rules.any { it is ProfileRule.Wifi }) {
            watchingWifi = true
            runCatching { watchWifi(context) }
        }
        if (!watchingAudio && rules.any { it == ProfileRule.Headphones }) {
            watchingAudio = true
            runCatching { watchAudio(context) }
        }
        if (!watchingUnlock) {
            watchingUnlock = true
            // Time alarms are inexact and can land late while the screen is off;
            // checking again on unlock keeps the profile right when it is seen.
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) = evaluate(context)
                },
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    private fun watchWifi(context: Context) {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) {
                    main.post { evaluate(context) }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val next = cleanSsid((caps.transportInfo as? WifiInfo)?.ssid)
                    if (next != ssid) {
                        ssid = next
                        main.post { evaluate(context) }
                    }
                }

                override fun onLost(network: Network) {
                    ssid = null
                    main.post { evaluate(context) }
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    main.post { evaluate(context) }
                }

                override fun onLost(network: Network) {
                    main.post { evaluate(context) }
                }
            }
        }
        connectivity.registerNetworkCallback(request, callback)
    }

    private fun watchAudio(context: Context) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                if (added.any { it.type in WIRED }) evaluate(context)
            }

            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                if (removed.any { it.type in WIRED }) evaluate(context)
            }
        }, main)
    }

    // ── time ─────────────────────────────────────────────────────────────────

    private fun schedule(context: Context, profiles: List<Profile>) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ProfileAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val next = ProfileRules.nextTimeChange(profiles.filterNot { it.isPersonal }, Calendar.getInstance())
        if (next == null) alarms.cancel(intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
    }

    private fun state(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("profile_auto", Context.MODE_PRIVATE)
}
