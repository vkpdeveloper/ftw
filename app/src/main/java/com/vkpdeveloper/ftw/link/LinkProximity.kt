package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Nearby (docs/companion-protocol-remote.md): while its switch in Settings >
 * Computers is on, the phone sends a small Bluetooth Low Energy beacon so a
 * paired computer can tell it is close, to connect sooner and, if the
 * person asks it to, lock when the phone walks away. Off by default.
 *
 * The beacon carries only [NearbyBeacon]'s token, which changes every
 * minute and means something only to a computer holding this phone's key,
 * and [NearbyBeacon.SERVICE_UUID], the same for every CalmOS phone, so a
 * computer can listen for this beacon alone.
 * Low-power interval, medium power, not connectable, no name: the cheapest
 * advertisement Android sends. Nothing runs while the switch is off,
 * Computers is off, Bluetooth is off or no computer is paired.
 *
 * All state lives on the main thread.
 */
object LinkProximity {
    const val FEATURE = "proximity"
    private const val TAG = "LinkProximity"

    /** The paired computers' file, which no backup copies: the key means nothing on another phone. */
    private const val FILE = "link_peers"
    private const val KEY = "nearbyKey"
    /** A beat after the period changes, so the new token is the current one everywhere. */
    private const val EPOCH_SLACK_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    private val watchingPeers = AtomicBoolean(false)
    private var knownPeers: Set<String>? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertisingEpoch = -1L
    private var bluetoothReceiver: BroadcastReceiver? = null
    @Volatile private var cachedKey: ByteArray? = null

    private val callback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) return
            Log.w(TAG, "Beacon did not start: $errorCode")
            main.post {
                advertiser = null
                advertisingEpoch = -1L
            }
        }
    }

    /** The runtime permission Nearby asks for when it is turned on, or null where Android grants it at install. */
    val permission: String?
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_ADVERTISE else null

    fun permitted(context: Context): Boolean {
        val needed = permission ?: return true
        return ContextCompat.checkSelfPermission(context, needed) == PackageManager.PERMISSION_GRANTED
    }

    /** Whether this phone has Bluetooth Low Energy at all. */
    fun supported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && adapter(context) != null

    @SuppressLint("MissingPermission")
    fun bluetoothOn(context: Context): Boolean = runCatching { adapter(context)?.isEnabled == true }.getOrDefault(false)

    /**
     * Whether hello lists [FEATURE]: the switch is on, Android allowed it,
     * Bluetooth is on and the phone can advertise. Computers forget the key
     * while it is not listed, so Bluetooth off never reads as walking away.
     */
    @SuppressLint("MissingPermission")
    fun listed(context: Context): Boolean {
        if (!Prefs(context).companionNearby || !permitted(context) || !bluetoothOn(context)) return false
        return runCatching { adapter(context)?.bluetoothLeAdvertiser != null }.getOrDefault(false)
    }

    /** Settings > Computers > Nearby. Turning it on makes a new key. Call on the main thread. */
    fun setEnabled(context: Context, on: Boolean) {
        val app = context.applicationContext
        if (on) rotate(app)
        Prefs(app).companionNearby = on
        Link.sync(app)
    }

    /** Matches the switches, Bluetooth and the paired list. Safe to call often, from any thread. */
    fun sync(context: Context) {
        val app = context.applicationContext
        watchPeers(app)
        main.post { if (knownPeers != null) refresh(app, announce = false) }
    }

    /**
     * `proximity.key`: the key computers use to recognise the beacon, and this
     * phone's clock, so a computer whose clock differs still knows which
     * minute's token is the current one.
     */
    fun keyReply(context: Context): JSONObject {
        if (!listed(context)) throw LinkError.denied("Nearby is off on this phone")
        return JSONObject()
            .put("key", Base64.encodeToString(key(context), Base64.NO_WRAP))
            .put("epochMs", NearbyBeacon.EPOCH_MS)
            .put("now", System.currentTimeMillis())
            .put("service", NearbyBeacon.SERVICE_ID)
    }

    // ── state ────────────────────────────────────────────────────────────────

    private fun watchPeers(app: Context) {
        if (!watchingPeers.compareAndSet(false, true)) return
        Link.scope.launch {
            LinkPeers.ensureLoaded(app)
            LinkPeers.peers.collect { list ->
                val now = list.map { it.fingerprint }.toSet()
                main.post { onPeers(app, now) }
            }
        }
    }

    private fun onPeers(app: Context, now: Set<String>) {
        val before = knownPeers
        knownPeers = now
        // An unpaired computer keeps the old key, which then no longer matches.
        if (before != null && (before - now).isNotEmpty() && Prefs(app).companionNearby) rotate(app)
        refresh(app, announce = false)
    }

    private fun refresh(app: Context, announce: Boolean) {
        val prefs = Prefs(app)
        val active = prefs.companionEnabled && prefs.companionNearby && !knownPeers.isNullOrEmpty()
        if (active) watchBluetooth(app) else unwatchBluetooth(app)
        if (active && listed(app)) advertise(app) else stop(app)
        // Bluetooth turned on or off: computers learn whether to trust the beacon.
        if (announce) Link.featuresChanged()
    }

    private fun rotate(app: Context) {
        val fresh = ByteArray(NearbyBeacon.KEY_BYTES).also { SecureRandom().nextBytes(it) }
        store(app).edit { putString(KEY, Base64.encodeToString(fresh, Base64.NO_WRAP)) }
        cachedKey = fresh
        // The next refresh restarts the beacon with the new token.
        advertisingEpoch = -1L
        Link.broadcast(JSONObject().put("t", "proximity.changed"))
    }

    private fun key(context: Context): ByteArray {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val saved = store(context).getString(KEY, null)
                ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                ?.takeIf { it.size == NearbyBeacon.KEY_BYTES }
            val key = saved ?: ByteArray(NearbyBeacon.KEY_BYTES).also {
                SecureRandom().nextBytes(it)
                store(context).edit { putString(KEY, Base64.encodeToString(it, Base64.NO_WRAP)) }
            }
            cachedKey = key
            return key
        }
    }

    // ── beacon ───────────────────────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun advertise(app: Context) {
        val now = System.currentTimeMillis()
        val epoch = NearbyBeacon.epochOf(now)
        if (advertiser != null && epoch == advertisingEpoch) {
            scheduleNext(app, now)
            return
        }
        stopBeacon()
        val next = runCatching { adapter(app)?.bluetoothLeAdvertiser }.getOrNull() ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            // 4 bytes on air beside the token's 16: 20 of the 31 a legacy advertisement holds.
            .addServiceUuid(ParcelUuid.fromString(NearbyBeacon.SERVICE_UUID))
            .addManufacturerData(NearbyBeacon.COMPANY_ID, NearbyBeacon.token(key(app), epoch))
            .build()
        runCatching { next.startAdvertising(settings, data, callback) }
            .onSuccess {
                advertiser = next
                advertisingEpoch = epoch
            }
            .onFailure { Log.w(TAG, "Beacon did not start", it) }
        scheduleNext(app, now)
    }

    private fun stop(app: Context) {
        stopBeacon()
        runCatching { alarms(app).cancel(epochIntent(app)) }
    }

    @SuppressLint("MissingPermission")
    private fun stopBeacon() {
        val current = advertiser ?: return
        advertiser = null
        advertisingEpoch = -1L
        runCatching { current.stopAdvertising(callback) }
    }

    /**
     * Wakes the phone when the token changes, once a minute while the beacon
     * is on. A handler would stall while the phone sleeps on the desk, which
     * is exactly when the beacon matters; this alarm is inexact (late by up
     * to about three quarters of the wait) but allowed while idle, and
     * computers still accept the previous period's token, so a late change
     * never reads as walking away.
     */
    private fun scheduleNext(app: Context, now: Long) {
        val at = SystemClock.elapsedRealtime() + NearbyBeacon.untilNextEpoch(now) + EPOCH_SLACK_MS
        runCatching { alarms(app).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, epochIntent(app)) }
    }

    private fun epochIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(
        app,
        0,
        Intent(app, EpochReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun watchBluetooth(app: Context) {
        if (bluetoothReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_OFF) refresh(app, announce = true)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        bluetoothReceiver = receiver
    }

    private fun unwatchBluetooth(app: Context) {
        val receiver = bluetoothReceiver ?: return
        bluetoothReceiver = null
        runCatching { app.unregisterReceiver(receiver) }
    }

    private fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun alarms(context: Context) = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun store(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The token's period ended: send the next one. */
    class EpochReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Keep the alarm's wake until the refresh that sync posts has run;
            // this runs on the main thread, so the finish below comes after it.
            val pending = goAsync()
            sync(context)
            main.post { pending.finish() }
        }
    }
}
