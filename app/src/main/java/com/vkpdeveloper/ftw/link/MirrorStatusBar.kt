package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.telephony.CarrierConfigManager
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.TimeZone
import java.util.concurrent.Executor

/**
 * `mirror.statusBar`: while the screen is shared with a computer that lists
 * it too, the phone tells it what its own status bar shows, with
 * `screen.statusBar`. The status bar comes through a screen capture as a
 * black strip on many phones, so the computer draws its own over it, and
 * this lets that bar show the phone's real clock format and time zone,
 * signal, battery and the icons of apps with notifications.
 *
 * Only what can be read with what the app already holds goes out; a field
 * it can't read is left out. Battery, ringer and Do not disturb go only to a
 * computer allowed `device`, and app icons only to one allowed
 * `notifications` while notifications go to computers at all. The whole
 * state goes on every change, at most once a second (the first at once);
 * each app's small icon goes once per share. Reading it takes many system
 * calls, so each share's watch has a thread of its own, apart from the main
 * thread and the screen encoder's.
 */
object MirrorStatusBar {
    const val FEATURE = "mirror.statusBar"
    const val EVENT = "screen.statusBar"

    /** At most one message this often. */
    const val GAP_MS = 1_000L
    /** Where Android doesn't tell every change, as of mobile signal before Android 12, the bar is read this often. */
    const val POLL_MS = 3_000L
    /** Notifications often come in bursts; the bar is told once they settle. */
    const val NOTIFICATIONS_SETTLE_MS = 500L
    /** One that never stops updating (a download) doesn't hold the rest back longer than this. */
    const val NOTIFICATIONS_SETTLE_MAX_MS = 3_000L
    const val MAX_APPS = 5
    const val ICON_PX = 48

    private const val TAG = "MirrorStatusBar"

    /** Not public in the SDK. */
    private const val SIM_STATE_CHANGED = "android.intent.action.SIM_STATE_CHANGED"
    /** After these another carrier may name LTE its own way. */
    private val CARRIER_ACTIONS = setOf(
        SIM_STATE_CHANGED,
        CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED,
        SubscriptionManager.ACTION_DEFAULT_SUBSCRIPTION_CHANGED,
    )

    private val main = Handler(Looper.getMainLooper())
    /** The share being told now. Main thread only; what it does runs on its own [Watch.handler]. */
    private var watch: Watch? = null

    /** A share started, or came back on a new connection, and its reply went out. Main thread. */
    internal fun onMirrorStarted(context: Context, session: ScreenMirror.Session) {
        watch?.let { it.handler.post(it::stop) }
        watch = null
        val connection = session.connection
        if (FEATURE !in connection.remoteFeatures) return
        watch = Watch(context.applicationContext, session, connection).also { it.handler.post(it::start) }
    }

    /**
     * The share stopped ([connection] null), or is held for its computer to
     * come back ([connection] the one that dropped). Any thread. The stop
     * runs later on the main thread, so a held share may have come back on a
     * new connection by then: its watch is left alone.
     */
    internal fun onMirrorStopped(session: ScreenMirror.Session, connection: LinkConnection? = null) {
        main.post {
            val w = watch ?: return@post
            if (!StatusBarReadings.stopEnds(w.session, w.connection, session, connection)) return@post
            w.handler.post(w::stop)
            watch = null
        }
    }

    /**
     * [session]'s picture paused or went on ([ScreenMirror.Session.pictureQuiet]):
     * the signal poll, on phones that need it, stops while nothing is shown,
     * and starts again with a fresh reading when the picture goes on.
     * Broadcasts and callbacks still tell changes meanwhile. Any thread.
     */
    internal fun onMirrorPaused(session: ScreenMirror.Session) {
        main.post { watch?.takeIf { it.session === session }?.let { it.handler.post(it::quietChanged) } }
    }

    /**
     * A notification came, went or changed rank, or which of them computers
     * may see changed. The list is read again only after this. Any thread.
     */
    fun notificationsChanged() {
        main.post { watch?.let { it.handler.post(it::notificationsChanged) } }
    }

    /** What is read and sent for one share. All of it runs on [handler], whose thread ends with [stop]. */
    private class Watch(
        val app: Context,
        val session: ScreenMirror.Session,
        val connection: LinkConnection,
    ) {
        private val thread = HandlerThread("mirror-status", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val handler = Handler(thread.looper)
        private val pace = StatusBarPace(GAP_MS)
        private var lastSent: String? = null
        private var scheduled = false
        private var stopped = false
        /** The poll is stopped while the share's picture is paused, and never runs where Android tells every change. */
        private var polling = false
        /** Apps whose small icon this computer has. */
        private val sentIcons = HashSet<String>()
        /** Small icons made so far, by app; null for one that would not load. */
        private val icons = HashMap<String, String?>()
        /** The apps with notifications, newest first; null to read them again. */
        private var apps: List<String>? = null
        /** When the burst of notifications now settling began. */
        private var settling: Long? = null
        /** Whether the carrier names LTE 4G; null to ask again. */
        private var lteAs4g: Boolean? = null
        private var receiver: BroadcastReceiver? = null
        private var network: ConnectivityManager.NetworkCallback? = null
        private var radio: Any? = null
        /** From the phone's display info (Android 12+): what its own bar names the network, 5G over LTE included. */
        @Volatile private var displayType: Int? = null
        @Volatile private var displayOverride = 0

        private val flushTask = Runnable {
            scheduled = false
            flush()
        }
        private val pollTask = object : Runnable {
            override fun run() {
                if (stopped || !polling) return
                poke()
                handler.postDelayed(this, POLL_MS)
            }
        }
        private val settleTask = Runnable {
            settling = null
            apps = null
            poke()
        }

        fun start() {
            listen()
            poke()
            quietChanged()
        }

        /** Polls while the share's picture goes out, and not while it is paused, unless every change is told. */
        fun quietChanged() {
            val told = receiver != null && network != null && radio != null
            val poll = !told && !session.pictureQuiet
            if (stopped || poll == polling) return
            polling = poll
            handler.removeCallbacks(pollTask)
            if (!poll) return
            // Signal may have changed unseen while paused.
            poke()
            handler.postDelayed(pollTask, POLL_MS)
        }

        fun stop() {
            stopped = true
            receiver?.let { r -> runCatching { app.unregisterReceiver(r) } }
            receiver = null
            network?.let { cb -> runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
            network = null
            val registered = radio
            radio = null
            if (registered != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { app.getSystemService(TelephonyManager::class.java)?.unregisterTelephonyCallback(registered as TelephonyCallback) }
            }
            // Drops what is still queued too.
            thread.quit()
        }

        fun notificationsChanged() {
            if (stopped) return
            val now = SystemClock.uptimeMillis()
            val first = settling ?: now
            settling = first
            handler.removeCallbacks(settleTask)
            handler.postAtTime(settleTask, settleAt(first, now, NOTIFICATIONS_SETTLE_MS, NOTIFICATIONS_SETTLE_MAX_MS))
        }

        /** Something may have changed: a send goes out once the gap since the last one has passed. */
        fun poke() {
            if (stopped || scheduled) return
            scheduled = true
            handler.postDelayed(flushTask, pace.wait(SystemClock.elapsedRealtime()))
        }

        private fun flush() {
            if (stopped || connection.closed) return
            val state = runCatching { read() }
                .onFailure { Log.w(TAG, "Could not read the status bar", it) }
                .getOrNull() ?: return
            val json = state.toJson()
            val text = json.toString()
            if (text == lastSent) return
            lastSent = text
            val fresh = JSONObject()
            for (pkg in state.apps.orEmpty()) {
                if (pkg in sentIcons) continue
                val icon = icons[pkg] ?: continue
                fresh.put(pkg, icon)
                sentIcons += pkg
            }
            if (fresh.length() > 0) json.put("icons", fresh)
            pace.sent(SystemClock.elapsedRealtime())
            connection.send(json.put("t", EVENT))
        }

        @SuppressLint("UnspecifiedRegisterReceiverFlag")
        private fun listen() {
            val watcher = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    // Already so when the share started, so its first reading has it.
                    if (isInitialStickyBroadcast) return
                    if (intent.action in CARRIER_ACTIONS) lteAs4g = null
                    poke()
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                // Daylight saving starts and ends with no broadcast of its own.
                addAction(Intent.ACTION_TIME_TICK)
                // A phone that follows its language's clock may change between 12 and 24 hours with it.
                addAction(Intent.ACTION_LOCALE_CHANGED)
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
                // The adapter's own tells only of the first device to connect and the last to go.
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(WifiManager.RSSI_CHANGED_ACTION)
                CARRIER_ACTIONS.forEach { addAction(it) }
            }
            // Exported: Bluetooth and telephony send theirs from processes of their own, which a receiver that is
            // not exported never hears. All of these are protected, so only the system can send them.
            runCatching { ContextCompat.registerReceiver(app, watcher, filter, null, handler, ContextCompat.RECEIVER_EXPORTED) }
                .onSuccess { receiver = watcher }
            val cm = app.getSystemService(ConnectivityManager::class.java)
            if (cm != null) {
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handler.post { poke() }
                    }

                    override fun onLost(network: Network) {
                        handler.post { poke() }
                    }

                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        handler.post { poke() }
                    }
                }
                // Every network, VPNs included.
                val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    // And VPNs set to leave this app out, which the phone's own bar shows all the same.
                    .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setIncludeOtherUidNetworks(true) }
                    .build()
                runCatching { cm.registerNetworkCallback(request, callback) }.onSuccess { network = callback }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val tm = app.getSystemService(TelephonyManager::class.java)
                if (tm != null) {
                    radio = runCatching {
                        val listener = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener, TelephonyCallback.SignalStrengthsListener {
                            private var level: Int? = null

                            override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
                                displayType = info.networkType
                                displayOverride = info.overrideNetworkType
                                poke()
                            }

                            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                                // Comes with every small change in signal; the bar only shows its level.
                                if (signalStrength.level == level) return
                                level = signalStrength.level
                                poke()
                            }
                        }
                        tm.registerTelephonyCallback(Executor { handler.post(it) }, listener)
                        listener
                    }.getOrNull()
                }
            }
        }

        /** The bar as the phone has it now. */
        private fun read(): StatusBarState {
            val fingerprint = connection.fingerprint
            val device = if (LinkPermissions.allows(app, fingerprint, "device.status")) runCatching { LinkDevice.status(app) }.getOrNull() else null
            val zone = TimeZone.getDefault()
            val net = networks()
            val cell = cell(net.mobileData)
            return StatusBarState(
                h24 = DateFormat.is24HourFormat(app),
                zone = zone.id,
                offsetMinutes = zone.getOffset(System.currentTimeMillis()) / 60_000,
                battery = device?.opt("battery")?.let { it as? Number }?.toInt(),
                charging = device?.takeIf { it.has("charging") }?.optBoolean("charging"),
                ringer = device?.optString("ringer")?.takeIf { it.isNotEmpty() },
                dnd = device?.takeIf { it.has("dnd") }?.optBoolean("dnd"),
                wifi = net.wifi,
                wifiLevel = if (net.wifi) wifiLevel(net.wifiRssi) else null,
                cell = cell.level,
                cellType = cell.label,
                data = net.mobileData,
                noSim = cell.noSim,
                airplane = airplane(),
                bluetooth = bluetoothOn(),
                btConnected = bluetoothConnected(),
                vpn = net.vpn,
                alarm = runCatching { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock != null }.getOrNull(),
                apps = if (LinkPermissions.allows(app, fingerprint, "notif.posted")) apps ?: readApps().also { apps = it } else emptyList(),
            )
        }

        /** The apps whose notifications the bar shows now, with their [icons] made. */
        private fun readApps(): List<String> {
            // Deep mode's alarm may come late, and the apps it holds back show again once its time is up.
            val prefs = Prefs(app)
            val left = if (prefs.deepModeActive) prefs.deepModeEndsAt - System.currentTimeMillis() else 0L
            if (left > 0) handler.postDelayed(settleTask, left)
            return LinkNotifications.statusBarApps(app, MAX_APPS).map { sbn ->
                val pkg = sbn.packageName
                if (!icons.containsKey(pkg)) icons[pkg] = smallIcon(sbn)
                pkg
            }
        }

        private class Networks(val wifi: Boolean, val wifiRssi: Int?, val mobileData: Boolean, val vpn: Boolean)

        @Suppress("DEPRECATION")
        private fun networks(): Networks {
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return Networks(false, null, false, false)
            val all = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
                .mapNotNull { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
            val wifi = all.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            val vpn = all.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            val cellular = all.any {
                it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
            // Mobile data carries the phone's internet while there is no working Wi-Fi.
            val wifiWorks = wifi?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            var rssi: Int? = null
            if (wifi != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                rssi = wifi.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }
            }
            if (wifi != null && rssi == null) {
                rssi = runCatching { app.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.rssi }.getOrNull()
            }
            return Networks(wifi != null, rssi, cellular && !wifiWorks, vpn)
        }

        private fun wifiLevel(rssi: Int?): Int? {
            if (rssi == null || !StatusBarReadings.validRssi(rssi)) return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val wm = app.applicationContext.getSystemService(WifiManager::class.java)
                val level = runCatching { wm?.let { StatusBarReadings.scaleLevel(it.calculateSignalLevel(rssi), it.maxSignalLevel) } }.getOrNull()
                if (level != null) return level
            }
            return StatusBarReadings.wifiLevel(rssi)
        }

        private class Cell(val level: Int?, val label: String?, val noSim: Boolean?)

        @SuppressLint("MissingPermission")
        private fun cell(mobileData: Boolean): Cell {
            val tm = app.getSystemService(TelephonyManager::class.java) ?: return Cell(null, null, null)
            val noSim = runCatching { tm.simState == TelephonyManager.SIM_STATE_ABSENT }.getOrNull()
            if (noSim == true) return Cell(null, null, true)
            val level = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { tm.signalStrength?.level }.getOrNull()?.let { StatusBarReadings.level(it) }
            } else null
            // The network's name needs READ_PHONE_STATE, which the phone may not have been given; it is left out then.
            val label = if (mobileData && phoneState()) {
                val type = displayType ?: runCatching { tm.dataNetworkType }.getOrNull()
                type?.let { StatusBarReadings.networkLabel(it, displayOverride, lteAs4g ?: readLteAs4g().also { lteAs4g = it }) }
            } else null
            return Cell(level, label, noSim)
        }

        private fun phoneState(): Boolean =
            ContextCompat.checkSelfPermission(app, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

        /** Whether the carrier names LTE 4G, as Android's own bar asks it; LTE when it can't tell. */
        private fun readLteAs4g(): Boolean = runCatching {
            val carrier = app.getSystemService(CarrierConfigManager::class.java)
            carrier?.config?.getBoolean(StatusBarReadings.SHOW_4G_FOR_LTE, false)
        }.getOrNull() ?: false

        private fun airplane(): Boolean =
            runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0 }.getOrDefault(false)

        @SuppressLint("MissingPermission")
        private fun bluetoothOn(): Boolean? {
            val adapter = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
            return runCatching { adapter?.isEnabled }.getOrNull()
                ?: runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0 }.getOrNull()
        }

        /** A headset or speaker connected; needs Nearby devices from Android 12, and is left out without it. */
        @SuppressLint("MissingPermission")
        private fun bluetoothConnected(): Boolean? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                return null
            }
            val adapter = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull() ?: return null
            return runCatching {
                if (!adapter.isEnabled) return@runCatching false
                listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET).any {
                    adapter.getProfileConnectionState(it) == BluetoothProfile.STATE_CONNECTED
                }
            }.getOrNull()
        }

        /** [sbn]'s small icon as the status bar draws it: its shape only, white on clear, as PNG base64. */
        private fun smallIcon(sbn: StatusBarNotification): String? = runCatching {
            val icon = sbn.notification?.smallIcon ?: return@runCatching null
            val drawable = icon.loadDrawable(app) ?: return@runCatching null
            val bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, ICON_PX, ICON_PX)
            drawable.draw(Canvas(bitmap))
            val pixels = IntArray(ICON_PX * ICON_PX)
            bitmap.getPixels(pixels, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX)
            val mask = StatusBarReadings.alphaMask(pixels) ?: return@runCatching null
            bitmap.setPixels(mask, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.onFailure { Log.w(TAG, "No small icon for ${sbn.packageName}", it) }.getOrNull()
    }
}

/** What `screen.statusBar` carries, but the icons; null fields are left out. */
internal data class StatusBarState(
    val h24: Boolean? = null,
    val zone: String? = null,
    val offsetMinutes: Int? = null,
    val battery: Int? = null,
    val charging: Boolean? = null,
    val ringer: String? = null,
    val dnd: Boolean? = null,
    val wifi: Boolean? = null,
    val wifiLevel: Int? = null,
    val cell: Int? = null,
    val cellType: String? = null,
    val data: Boolean? = null,
    val noSim: Boolean? = null,
    val airplane: Boolean? = null,
    val bluetooth: Boolean? = null,
    val btConnected: Boolean? = null,
    val vpn: Boolean? = null,
    val alarm: Boolean? = null,
    val apps: List<String>? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        h24?.let { put("h24", it) }
        zone?.let { put("zone", it) }
        offsetMinutes?.let { put("offset", it) }
        battery?.let { put("battery", it.coerceIn(0, 100)) }
        charging?.let { put("charging", it) }
        ringer?.let { put("ringer", it) }
        dnd?.let { put("dnd", it) }
        wifi?.let { put("wifi", it) }
        wifiLevel?.let { put("wifiLevel", it.coerceIn(0, 4)) }
        cell?.let { put("cell", it.coerceIn(0, 4)) }
        cellType?.let { put("cellType", it) }
        data?.let { put("data", it) }
        noSim?.let { put("noSim", it) }
        airplane?.let { put("airplane", it) }
        bluetooth?.let { put("bluetooth", it) }
        btConnected?.let { put("btConnected", it) }
        vpn?.let { put("vpn", it) }
        alarm?.let { put("alarm", it) }
        apps?.let { put("apps", JSONArray(it)) }
    }
}

/**
 * When the next `screen.statusBar` may go: at once the first time, then no
 * sooner than [gapMs] after the last one.
 */
internal class StatusBarPace(private val gapMs: Long) {
    private var last: Long? = null

    /** Ms to wait at [now] before sending; 0 to send now. */
    fun wait(now: Long): Long {
        val at = last ?: return 0
        return (at + gapMs - now).coerceIn(0, gapMs)
    }

    fun sent(now: Long) {
        last = now
    }
}

/** Pure readings for the status bar, kept apart so tests can run them. */
internal object StatusBarReadings {
    /** CarrierConfigManager's KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL. */
    const val SHOW_4G_FOR_LTE = "show_4g_for_lte_data_icon_bool"

    // TelephonyManager's NETWORK_TYPE_* values.
    private const val GPRS = 1
    private const val EDGE = 2
    private const val UMTS = 3
    private const val CDMA = 4
    private const val EVDO_0 = 5
    private const val EVDO_A = 6
    private const val RTT = 7
    private const val HSDPA = 8
    private const val HSUPA = 9
    private const val HSPA = 10
    private const val IDEN = 11
    private const val EVDO_B = 12
    private const val LTE = 13
    private const val EHRPD = 14
    private const val HSPAP = 15
    private const val GSM = 16
    private const val TD_SCDMA = 17
    private const val LTE_CA = 19
    private const val NR = 20

    // TelephonyDisplayInfo's OVERRIDE_NETWORK_TYPE_* values.
    private const val OVERRIDE_LTE_CA = 1
    private const val OVERRIDE_LTE_ADVANCED_PRO = 2
    private const val OVERRIDE_NR_NSA = 3
    private const val OVERRIDE_NR_NSA_MMWAVE = 4
    private const val OVERRIDE_NR_ADVANCED = 5

    /**
     * What the status bar names a data network of [type], with the display's
     * [override] (5G on an LTE anchor, LTE+ and so on), as Android's own bar
     * does. [lteAs4g]: the carrier shows LTE as 4G. Null for an unknown type,
     * and for Wi-Fi calling, which shows no name.
     */
    fun networkLabel(type: Int, override: Int = 0, lteAs4g: Boolean = false): String? {
        when (override) {
            OVERRIDE_NR_NSA, OVERRIDE_NR_NSA_MMWAVE, OVERRIDE_NR_ADVANCED -> return "5G"
            OVERRIDE_LTE_CA, OVERRIDE_LTE_ADVANCED_PRO -> return if (lteAs4g) "4G+" else "LTE+"
        }
        return when (type) {
            NR -> "5G"
            LTE -> if (lteAs4g) "4G" else "LTE"
            LTE_CA -> if (lteAs4g) "4G+" else "LTE+"
            HSPAP -> "H+"
            HSDPA, HSUPA, HSPA -> "H"
            UMTS, TD_SCDMA, EVDO_0, EVDO_A, EVDO_B, EHRPD -> "3G"
            EDGE -> "E"
            GPRS, GSM -> "G"
            CDMA, RTT, IDEN -> "1X"
            else -> null
        }
    }

    /**
     * Whether a stop for [session] ends the watch of [watched] on
     * [watchedOn]. A stop for one [connection] ends only a watch on that
     * connection, so a late stop from a dropped connection leaves the watch
     * of the share taken back on a new one. A stop with no connection is the
     * share's end and ends its watch on any.
     */
    fun stopEnds(watched: Any, watchedOn: Any, session: Any, connection: Any?): Boolean =
        watched === session && (connection == null || watchedOn === connection)

    /** A signal level kept to 0..4. */
    fun level(raw: Int): Int = raw.coerceIn(0, 4)

    /** A level out of [max] as one out of 4; null when there is no scale. */
    fun scaleLevel(level: Int, max: Int): Int? {
        if (max <= 0) return null
        return Math.round(level.coerceIn(0, max) * 4f / max).coerceIn(0, 4)
    }

    /** Whether [rssi] is a reading, not Android's "unknown". */
    fun validRssi(rssi: Int): Boolean = rssi > -127 && rssi < 0

    /** Wi-Fi bars 0..4 from [rssi] in dBm, as older Android counts them: -100 dBm and under is none, -55 and over is full. */
    fun wifiLevel(rssi: Int): Int = when {
        rssi <= -100 -> 0
        rssi >= -55 -> 4
        else -> ((rssi + 100) * 4 / 45).coerceIn(0, 4)
    }

    /**
     * [pixels] (ARGB) as a mask: white, keeping each pixel's alpha, as the
     * status bar tints small icons. Null when nothing shows.
     */
    fun alphaMask(pixels: IntArray): IntArray? {
        var any = false
        val out = IntArray(pixels.size) { i ->
            val alpha = pixels[i] ushr 24
            if (alpha != 0) any = true
            (alpha shl 24) or 0xFFFFFF
        }
        return if (any) out else null
    }
}
