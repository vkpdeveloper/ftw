package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * The phone's microphone as a computer's input device. The phone records
 * 48 kHz mono 16-bit PCM and sends it as one live stream, 10 ms a chunk;
 * the computer feeds it into its "CalmOS Phone Mic" device, which any app
 * there can pick. Off for every computer until the person turns on "Use the
 * phone as a mic" for it in Settings > Computers.
 *
 * Wire: the phone asks `mic.start` {stream, codec "pcm", bits, rate,
 * channels, hold} and the computer answers ok, or err when its device is not
 * set up. Either side ends it with a `mic.stop` event. A computer can ask
 * for it with `mic.ask` {on}; Android only lets the mic start while CalmOS
 * is in front, so when it isn't, the phone posts a tap-to-start notification.
 */
object PhoneMic {
    const val FEATURE = "mic"
    const val ACCESS = "mic"
    const val START = "mic.start"
    const val STOP = "mic.stop"
    const val STATE = "mic.state"
    const val ASK = "mic.ask"
    val REQUESTS = setOf(ASK)

    const val RATE = 48_000
    /** 10 ms of 16-bit mono: small enough that talking feels live. */
    const val CHUNK_BYTES = RATE / 100 * 2
    /** More than this much not yet acknowledged and new audio is dropped, so the delay never grows. */
    const val MAX_BACKLOG_BYTES = RATE * 2 / 4

    private const val TAG = "PhoneMic"
    private const val CHANNEL = "link_mic"
    internal const val LIVE_NOTIFICATION = 0x11_4D
    private const val ASK_NOTIFICATION = 0x11_4E
    private const val FILE = "phone_mic"
    private const val LAST = "last"

    sealed interface State {
        data object Off : State
        data class Starting(val computer: String, val hold: Boolean) : State
        data class On(val computer: String, val hold: Boolean) : State
    }

    private val mutable = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = mutable
    private val main = Handler(Looper.getMainLooper())

    @Volatile internal var live: MicSession? = null
        private set

    /** Computers that can take the mic now: connected, set up for it, and allowed in Settings > Computers. */
    fun eligible(context: Context): List<LinkConnection> =
        Link.readyConnections.filter { FEATURE in it.remoteFeatures && LinkPermissions.isOn(context, it.fingerprint, access()) }

    fun available(context: Context): Boolean = eligible(context).isNotEmpty()

    fun canRecord(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The computer the mic goes to: [fingerprint] when given, else the one used last, else the first. */
    fun target(context: Context, fingerprint: String? = null): LinkConnection? {
        val all = eligible(context)
        val wanted = fingerprint ?: prefs(context).getString(LAST, null)
        return all.firstOrNull { it.fingerprint == wanted } ?: if (fingerprint != null) null else all.firstOrNull()
    }

    private fun access(): LinkAccess = LinkPermissions.all.first { it.key == ACCESS }

    /**
     * Starts the mic for [fingerprint] (or [target]). Call only while CalmOS
     * is in front or from a notification tap: Android refuses a microphone
     * foreground service otherwise.
     */
    fun start(context: Context, hold: Boolean, fingerprint: String? = null): Boolean {
        val app = context.applicationContext
        val connection = target(app, fingerprint) ?: return false.also { toast(app, "No computer is set up for the phone mic") }
        if (!canRecord(app)) return false.also { toast(app, "Microphone access is off for CalmOS") }
        live?.let { running ->
            if (running.connection === connection) {
                running.setHold(hold)
                return true
            }
            running.stop(tellComputer = true)
        }
        val intent = Intent(app, PhoneMicService::class.java)
            .setAction(PhoneMicService.ACTION_START)
            .putExtra(PhoneMicService.EXTRA_FINGERPRINT, connection.fingerprint)
            .putExtra(PhoneMicService.EXTRA_HOLD, hold)
        val started = runCatching { ContextCompat.startForegroundService(app, intent) }
        if (started.isFailure) {
            Log.w(TAG, "Could not start the mic service", started.exceptionOrNull())
            toast(app, "Android did not let the mic start")
            return false
        }
        mutable.value = State.Starting(connection.peerName, hold)
        refresh(app)
        return true
    }

    /** Ends the mic; the computer is told unless it asked for the stop. */
    fun stop(context: Context) {
        live?.stop(tellComputer = true)
        context.applicationContext.stopService(Intent(context.applicationContext, PhoneMicService::class.java))
        if (live == null) settleOff(context.applicationContext)
    }

    /** From the pad: a held mic stays on after a double tap. */
    fun lock() {
        live?.setHold(false)
    }

    internal fun onSessionCreated(session: MicSession) {
        live = session
    }

    internal fun onSessionStarted(context: Context, session: MicSession) {
        if (live !== session) return
        prefs(context).edit { putString(LAST, session.connection.fingerprint) }
        mutable.value = State.On(session.connection.peerName, session.hold)
        refresh(context)
    }

    internal fun onHoldChanged(context: Context, session: MicSession) {
        if (live !== session) return
        mutable.value = State.On(session.connection.peerName, session.hold)
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(LIVE_NOTIFICATION, liveNotification(context, session.connection.peerName, session.hold))
        }
    }

    internal fun onSessionEnded(context: Context, session: MicSession?, error: String?) {
        val running = live
        if (running != null && running !== session) {
            if (session == null && error != null) toast(context, error)
            return
        }
        live = null
        if (error != null) toast(context, error)
        settleOff(context)
        context.stopService(Intent(context, PhoneMicService::class.java))
    }

    private fun settleOff(context: Context) {
        mutable.value = State.Off
        refresh(context)
    }

    /** The connection to [connection]'s computer closed. */
    fun stopFor(connection: LinkConnection) {
        live?.takeIf { it.connection === connection }?.stop(tellComputer = false)
    }

    /** The computer ended it (`mic.stop`). */
    fun onComputerStop(connection: LinkConnection) {
        live?.takeIf { it.connection === connection }?.stop(tellComputer = false)
    }

    /** A computer's hello came in: what it can take may have changed. */
    fun onRemoteHello(context: Context) {
        refresh(context.applicationContext)
        LinkService.update(context.applicationContext)
    }

    /** `mic.ask` {on}: the computer's own toggle. */
    fun ask(context: Context, connection: LinkConnection, message: JSONObject): JSONObject {
        val on = message.optBoolean("on", true)
        val running = live?.takeIf { it.connection === connection }
        if (!on) {
            running?.stop(tellComputer = false)
            return JSONObject().put("on", false)
        }
        if (running != null) return JSONObject().put("on", true)
        if (eligible(context).none { it === connection }) throw LinkError.unsupported("The phone mic is not set up for this computer")
        if (LiveWifi.inFront(context) && canRecord(context)) {
            if (start(context, hold = false, fingerprint = connection.fingerprint)) return JSONObject().put("on", true)
        }
        showAsk(context, connection)
        return JSONObject().put("on", false).put("pending", true)
    }

    private fun showAsk(context: Context, connection: LinkConnection) {
        ensureChannel(context)
        val tap = PendingIntent.getActivity(
            context,
            5,
            PhoneMicActivity.toggle(context, connection.fingerprint),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_hi_mic)
            .setContentTitle("Use the phone as a mic for ${connection.peerName}?")
            .setContentText("Tap to turn the mic on")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ASK_NOTIFICATION, notification) }
    }

    internal fun clearAsk(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(ASK_NOTIFICATION) }
    }

    internal fun liveNotification(context: Context, to: String, hold: Boolean): android.app.Notification {
        ensureChannel(context)
        val stop = PendingIntent.getService(
            context,
            6,
            Intent(context, PhoneMicService::class.java).setAction(PhoneMicService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pad = PendingIntent.getActivity(
            context,
            7,
            PhoneMicActivity.pad(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_hi_mic)
            .setContentTitle("Phone mic on for $to")
            .setContentText(if (hold) "Let go to stop" else "$to hears this phone's mic")
            .setContentIntent(pad)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Phone mic for computers", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            )
        }
    }

    private fun refresh(context: Context) {
        PhoneMicTile.refresh(context)
    }

    private fun toast(context: Context, text: String) {
        main.post { runCatching { Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show() } }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

/** What a press and a release on the pad mean: hold to talk, double-tap to keep it on, tap again to stop. */
internal class MicPad(private val tapMs: Long = TAP_MS, private val doubleMs: Long = DOUBLE_MS) {
    enum class Mode { OFF, HOLDING, WAITING, LOCKED }
    enum class Act { NONE, START, LOCK, STOP }

    var mode = Mode.OFF
        private set
    private var pressedAt = 0L
    private var releasedAt = 0L
    private var swallowRelease = false

    fun press(now: Long): Act = when (mode) {
        Mode.OFF -> {
            mode = Mode.HOLDING
            pressedAt = now
            Act.START
        }
        Mode.WAITING -> {
            mode = Mode.LOCKED
            swallowRelease = true
            Act.LOCK
        }
        Mode.LOCKED -> {
            mode = Mode.OFF
            swallowRelease = true
            Act.STOP
        }
        Mode.HOLDING -> Act.NONE
    }

    fun release(now: Long): Act {
        if (swallowRelease) {
            swallowRelease = false
            return Act.NONE
        }
        if (mode != Mode.HOLDING) return Act.NONE
        // A quick tap may be the first half of a double tap, so the mic stays on a moment longer.
        if (now - pressedAt < tapMs) {
            mode = Mode.WAITING
            releasedAt = now
            return Act.NONE
        }
        mode = Mode.OFF
        return Act.STOP
    }

    /** Call while [mode] is [Mode.WAITING]: no second tap came in time. */
    fun tick(now: Long): Act {
        if (mode != Mode.WAITING || now - releasedAt < doubleMs) return Act.NONE
        mode = Mode.OFF
        return Act.STOP
    }

    /** The mic was turned on or off somewhere else (the tile, the notification, the computer). */
    fun sync(on: Boolean, hold: Boolean) {
        swallowRelease = false
        mode = when {
            !on -> Mode.OFF
            mode == Mode.HOLDING || mode == Mode.WAITING -> mode
            hold -> Mode.HOLDING
            else -> Mode.LOCKED
        }
    }

    companion object {
        const val TAP_MS = 250L
        const val DOUBLE_MS = 400L
    }
}

/** Skips audio once the computer falls behind, so the delay stays near zero. */
internal object MicBacklog {
    fun send(unacked: Long, max: Long = PhoneMic.MAX_BACKLOG_BYTES.toLong()): Boolean = unacked <= max
}

/** One live mic to one computer, on a thread of its own. */
@SuppressLint("MissingPermission")
internal class MicSession(
    private val context: Context,
    val connection: LinkConnection,
    hold: Boolean,
    private val onEnd: (MicSession, String?) -> Unit,
) {
    @Volatile var hold = hold
        private set
    @Volatile private var stopped = false
    @Volatile private var announced = false
    private var recorder: AudioRecord? = null
    private var stream = 0

    fun begin() {
        PhoneMic.onSessionCreated(this)
        Thread({ run() }, "link-mic").start()
    }

    fun setHold(value: Boolean) {
        if (hold == value) return
        hold = value
        if (announced && !connection.closed) connection.send(JSONObject().put("t", PhoneMic.STATE).put("hold", value))
        PhoneMic.onHoldChanged(context, this)
    }

    private fun run() {
        var error: String? = null
        try {
            val min = AudioRecord.getMinBufferSize(PhoneMic.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) throw LinkError.unsupported("This phone can't record at 48 kHz")
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                PhoneMic.RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, PhoneMic.CHUNK_BYTES * 4),
            )
            recorder = record
            if (record.state != AudioRecord.STATE_INITIALIZED) throw LinkError.busy("Another app is using the mic")
            if (stopped) return
            LiveWifi.hold(context, this)
            stream = connection.newStreamId()
            connection.openStream(stream)
            val fields = JSONObject()
                .put("stream", stream)
                .put("codec", "pcm")
                .put("bits", 16)
                .put("rate", PhoneMic.RATE)
                .put("channels", 1)
                .put("hold", hold)
            runBlocking { LinkRequests.send(connection, PhoneMic.START, fields, timeoutMs = 8_000) }
            synchronized(this) {
                if (stopped) return
                announced = true
            }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw LinkError.busy("Another app is using the mic")
            PhoneMic.onSessionStarted(context, this)
            val chunk = ByteArray(PhoneMic.CHUNK_BYTES)
            while (!stopped && !connection.closed) {
                var got = 0
                while (got < chunk.size && !stopped) {
                    val read = record.read(chunk, got, chunk.size - got)
                    if (read <= 0) break
                    got += read
                }
                if (stopped || got <= 0) break
                if (!MicBacklog.send(connection.unacked(stream))) continue
                if (!connection.sendChunk(stream, chunk, 0, got, wait = false)) break
            }
        } catch (e: LinkError) {
            error = e.message
        } catch (e: Exception) {
            Log.w("MicSession", "The mic stopped", e)
            error = "The phone mic stopped"
        } finally {
            stop(tellComputer = true, error = error)
            runCatching { recorder?.release() }
            recorder = null
            // Asked for but never live: the computer drops what it accepted.
            if (!announced && stream != 0 && !connection.closed) connection.cancelStream(stream)
            LiveWifi.release(this)
        }
    }

    /** Safe from any thread: stopping the recorder wakes the reading thread, which cleans up. */
    @Synchronized
    fun stop(tellComputer: Boolean, error: String? = null) {
        if (stopped) return
        stopped = true
        runCatching { recorder?.stop() }
        if (announced && !connection.closed) {
            connection.endStream(stream, null)
            if (tellComputer) connection.send(JSONObject().put("t", PhoneMic.STOP))
        }
        onEnd(this, error)
    }
}

/**
 * The microphone foreground service Android requires while the phone records
 * for a computer. Started only from [PhoneMicActivity] (the tile, the pad,
 * the notification) or by [PhoneMic.ask] while CalmOS is in front.
 */
class PhoneMicService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PhoneMic.live?.stop(tellComputer = true)
            stopSelf()
            return START_NOT_STICKY
        }
        val fingerprint = intent?.getStringExtra(EXTRA_FINGERPRINT)
        val hold = intent?.getBooleanExtra(EXTRA_HOLD, false) ?: false
        val connection = fingerprint?.let { PhoneMic.target(this, it) }
        val name = connection?.peerName ?: "a computer"
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            ServiceCompat.startForeground(this, PhoneMic.LIVE_NOTIFICATION, PhoneMic.liveNotification(this, name, hold), type)
        } catch (e: Exception) {
            Log.w(TAG, "Could not go to the foreground", e)
            PhoneMic.onSessionEnded(applicationContext, null, "Android did not let the mic start")
            stopSelf()
            return START_NOT_STICKY
        }
        if (connection == null) {
            PhoneMic.onSessionEnded(applicationContext, null, "The computer is not connected")
            stopSelf()
            return START_NOT_STICKY
        }
        PhoneMic.clearAsk(this)
        if (PhoneMic.live?.connection === connection) return START_NOT_STICKY
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "calmos:mic")
            .apply { acquire(MAX_SESSION_MS) }
        val app = applicationContext
        MicSession(app, connection, hold) { ended, error -> PhoneMic.onSessionEnded(app, ended, error) }.begin()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        PhoneMic.live?.stop(tellComputer = true)
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PhoneMicService"
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_FINGERPRINT = "fingerprint"
        const val EXTRA_HOLD = "hold"
        private const val MAX_SESSION_MS = 4 * 60 * 60_000L
    }
}

object PhoneMicTile {
    fun refresh(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching { TileService.requestListeningState(context, ComponentName(context, PhoneMicTileService::class.java)) }
    }
}

/**
 * Quick Settings tile "Phone mic": a tap turns the mic on for the computer
 * used last, or off. Holding the tile opens the hold-to-talk pad.
 */
@RequiresApi(Build.VERSION_CODES.N)
class PhoneMicTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val state = PhoneMic.state.value
        val target = PhoneMic.target(this)
        tile.state = when {
            state != PhoneMic.State.Off -> Tile.STATE_ACTIVE
            target != null -> Tile.STATE_INACTIVE
            else -> Tile.STATE_UNAVAILABLE
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_hi_mic)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (state) {
                is PhoneMic.State.On -> state.computer
                is PhoneMic.State.Starting -> "Connecting"
                PhoneMic.State.Off -> target?.peerName ?: "No computer"
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (PhoneMic.state.value != PhoneMic.State.Off) {
            PhoneMic.stop(this)
            onStartListening()
            return
        }
        // The tile shows on the lock screen too; the mic turns on only once the phone is unlocked.
        if (isLocked) unlockAndRun { turnOn() } else turnOn()
    }

    /** Through a see-through screen: Android starts a mic service only while the app is in front. */
    private fun turnOn() {
        val open = PhoneMicActivity.toggle(this, null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }
}
