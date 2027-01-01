package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * The phone as a computer's headset: what the computer plays comes out of
 * whatever the phone plays to (its earbuds, a speaker), and the computer's
 * own speakers stay quiet. Off for every computer until the person turns on
 * "Play the computer's sound" for it in Settings > Computers.
 *
 * Wire: the computer asks `headset.start` {stream, codec "pcm", bits 16,
 * rate 48000, channels 2} and sends raw PCM on the stream, 20 ms a chunk;
 * the phone plays it as media. Either side ends it with a `headset.stop`
 * event {reason?}. When a call rings or starts here, phone or app call, the
 * phone goes quiet and sends `headset.call` {active: true}; the computer
 * pauses what it plays, and plays it again on {active: false}. The phone
 * asks `headset.ask` {on} from its tile.
 */
object PhoneHeadset {
    const val FEATURE = "headset"
    const val ACCESS = "headset"
    const val START = "headset.start"
    const val STOP = "headset.stop"
    const val CALL = "headset.call"
    const val ASK = "headset.ask"
    private const val ASK_TIMEOUT_MS = 60_000L

    const val RATE = 48_000
    const val CHANNELS = 2
    /** About 120 ms of sound buffered here; past that new sound is dropped, so the delay never grows. */
    const val BUFFER_BYTES = RATE * CHANNELS * 2 * 120 / 1000

    private const val TAG = "PhoneHeadset"
    private const val CHANNEL = "link_headset"
    internal const val LIVE_NOTIFICATION = 0x11_4F

    sealed interface State {
        data object Off : State
        data class On(val computer: String, val calling: Boolean) : State
    }

    private val mutable = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = mutable
    private val main = Handler(Looper.getMainLooper())

    @Volatile internal var live: HeadsetSession? = null
        private set

    /** Computers that can play here now: connected, able to, and allowed in Settings > Computers. */
    fun eligible(context: Context): List<LinkConnection> =
        Link.readyConnections.filter { FEATURE in it.remoteFeatures && LinkPermissions.isOn(context, it.fingerprint, access()) }

    private fun access(): LinkAccess = LinkPermissions.all.first { it.key == ACCESS }

    /**
     * `headset.start`, on the reader thread so the stream is taken before
     * its chunks. Answers the request itself; null when it is refused.
     */
    fun receive(context: Context, connection: LinkConnection, message: JSONObject): LinkStreamSink? {
        val app = context.applicationContext
        val id = message.optInt("id")
        val stream = message.optInt("stream")
        fun refuse(error: LinkError): LinkStreamSink? {
            connection.replyError(id, error)
            connection.send(JSONObject().put("t", "stream.cancel").put("stream", stream))
            return null
        }
        if (!HeadsetFormat.accepts(message)) return refuse(LinkError.unsupported("The phone plays 48 kHz stereo 16-bit PCM"))
        live?.stop(tellComputer = live?.connection !== connection, reason = "${connection.peerName} is playing on this phone now")
        val session = try {
            HeadsetSession(app, connection) { ended, reason -> onSessionEnded(app, ended, reason) }.also { it.begin() }
        } catch (e: LinkError) {
            return refuse(e)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start playing", e)
            return refuse(LinkError.failed("The phone could not start playing"))
        }
        live = session
        mutable.value = State.On(connection.peerName, calling = false)
        showLive(app, session)
        connection.reply(id, JSONObject())
        PhoneHeadsetTile.refresh(app)
        return session
    }

    /** The computer ended it (`headset.stop`). */
    fun onComputerStop(connection: LinkConnection) {
        live?.takeIf { it.connection === connection }?.stop(tellComputer = false)
    }

    /** The connection to [connection]'s computer closed. */
    fun stopFor(connection: LinkConnection) {
        live?.takeIf { it.connection === connection }?.stop(tellComputer = false)
    }

    /** From the notification or the tile: stops here and tells the computer. */
    fun stop(context: Context) {
        live?.stop(tellComputer = true)
        settleOff(context.applicationContext)
    }

    /** The tile: asks the computer used last (or the first) to play here, or to stop. */
    fun ask(context: Context, on: Boolean) {
        val app = context.applicationContext
        if (!on) return stop(app)
        val connection = eligible(app).firstOrNull() ?: return toast(app, "No computer is set up to play on this phone")
        Thread({
            // A Mac answers only once macOS's Microphone question is answered, the first time, so this waits a minute.
            val error = runCatching { runBlocking { LinkRequests.send(connection, ASK, JSONObject().put("on", true), timeoutMs = ASK_TIMEOUT_MS) } }.exceptionOrNull()
            if (error != null) toast(app, error.message ?: "${connection.peerName} could not play on this phone")
            PhoneHeadsetTile.refresh(app)
        }, "headset-ask").start()
    }

    internal fun onCallChanged(context: Context, session: HeadsetSession, calling: Boolean) {
        if (live !== session) return
        mutable.value = State.On(session.connection.peerName, calling)
        showLive(context, session)
    }

    private fun onSessionEnded(context: Context, session: HeadsetSession, reason: String?) {
        if (live !== session) return
        live = null
        if (reason != null) toast(context, reason)
        settleOff(context)
    }

    private fun settleOff(context: Context) {
        mutable.value = State.Off
        context.stopService(Intent(context, PhoneHeadsetService::class.java))
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(LIVE_NOTIFICATION) }
        PhoneHeadsetTile.refresh(context)
    }

    /**
     * The media foreground service, so Android lets the sound play on with
     * the screen off. Started from the background Android may refuse it;
     * the sound still plays while the link keeps CalmOS running, so the same
     * notification is posted on its own then.
     */
    private fun showLive(context: Context, session: HeadsetSession) {
        if (!PhoneHeadsetService.running) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, PhoneHeadsetService::class.java)) }
                .onFailure { Log.i(TAG, "Playing without the media service: ${it.javaClass.simpleName}") }
        }
        val notification = liveNotification(context, session.connection.peerName, session.calling)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(LIVE_NOTIFICATION, notification) }
    }

    internal fun liveNotification(context: Context, from: String, calling: Boolean): Notification {
        ensureChannel(context)
        val stop = PendingIntent.getService(
            context,
            8,
            Intent(context, PhoneHeadsetService::class.java).setAction(PhoneHeadsetService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_hi_headphones)
            .setContentTitle("Playing $from")
            .setContentText(if (calling) "Paused for your call. It plays again after." else "A call on this phone pauses it")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Computer sound on this phone", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            )
        }
    }

    private fun toast(context: Context, text: String) {
        main.post { runCatching { Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show() } }
    }
}

/** What `headset.start` must describe for the phone to play it. */
internal object HeadsetFormat {
    fun accepts(message: JSONObject): Boolean =
        message.optInt("stream") != 0 &&
            message.optString("codec", "pcm") == "pcm" &&
            message.optInt("bits", 16) == 16 &&
            message.optInt("rate", PhoneHeadset.RATE) == PhoneHeadset.RATE &&
            message.optInt("channels", PhoneHeadset.CHANNELS) == PhoneHeadset.CHANNELS
}

/**
 * Whether a call has the phone now, from [AudioManager.getMode]: ringing,
 * a phone call, an app call (WhatsApp, Meet) or call screening. Anything but
 * normal is a call.
 */
internal object HeadsetCalls {
    fun calling(mode: Int): Boolean = mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_INVALID && mode != AudioManager.MODE_CURRENT
}

/**
 * When the sound output can rest: after [REST_AFTER_MS] with nothing to hear,
 * whether the computer sent silence or stopped sending. The first chunk with
 * sound wakes it. Times are ms on one clock.
 */
internal class HeadsetRest {
    var resting = true
        private set
    private var soundAt = 0L

    /** Whether to play this chunk: all but silence while resting. */
    fun plays(bytes: ByteArray, offset: Int, length: Int, now: Long): Boolean {
        for (i in offset until offset + length) {
            if (bytes[i].toInt() != 0) {
                soundAt = now
                resting = false
                return true
            }
        }
        return !resting
    }

    /** Rests if it has been quiet long enough. Returns the ms until the next check, 0 once resting. */
    fun check(now: Long): Long {
        val left = (soundAt + REST_AFTER_MS - now).coerceAtLeast(0L)
        if (left == 0L) resting = true
        return left
    }

    companion object {
        const val REST_AFTER_MS = 2_000L
    }
}

/** One computer playing here: an [AudioTrack] fed from the stream, quiet during calls and paused through silence. */
internal class HeadsetSession(
    private val context: Context,
    val connection: LinkConnection,
    private val onEnd: (HeadsetSession, String?) -> Unit,
) : LinkStreamSink {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val track: AudioTrack
    private val watcher = HandlerThread("headset-calls").apply { start() }
    private val handler = Handler(watcher.looper)
    private var focus: AudioFocusRequest? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    @Volatile var calling = false
        private set
    /** Another app took the sound here (a video, a voice note): quiet until it is done. */
    @Volatile private var ducked = false
    @Volatile private var stopped = false
    private val rest = HeadsetRest()

    init {
        val min = AudioTrack.getMinBufferSize(PhoneHeadset.RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw LinkError.unsupported("This phone can't play 48 kHz stereo")
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(PhoneHeadset.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(min, PhoneHeadset.BUFFER_BYTES))
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        track = builder.build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw LinkError.busy("The phone could not open its sound output")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener({ change -> onFocus(change) }, handler)
                .build()
        }
    }

    fun begin() {
        focus?.let { audio.requestAudioFocus(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnModeChangedListener(::onMode)
            audio.addOnModeChangedListener({ handler.post(it) }, listener)
            modeListener = listener
            handler.post { onMode(audio.mode) }
        } else {
            handler.post(::pollMode)
        }
    }

    private fun onFocus(change: Int) {
        ducked = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        applyVolume()
    }

    /** Android tells apps when the mode changes only from Android 12. */
    private fun pollMode() {
        if (stopped) return
        onMode(audio.mode)
        handler.postDelayed(::pollMode, CALL_POLL_MS)
    }

    /** AudioManager's mode is the one signal that covers phone calls and app calls alike. */
    private fun onMode(mode: Int) {
        if (stopped) return
        val now = HeadsetCalls.calling(mode)
        if (now == calling) return
        calling = now
        applyVolume()
        if (!connection.closed) connection.send(JSONObject().put("t", PhoneHeadset.CALL).put("active", now))
        PhoneHeadset.onCallChanged(context, this, now)
    }

    private fun applyVolume() {
        runCatching { track.setVolume(if (calling || ducked) 0f else AudioTrack.getMaxVolume()) }
    }

    @Synchronized
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (stopped || calling) return
        val waking = rest.resting
        if (!rest.plays(bytes, offset, length, SystemClock.uptimeMillis())) return
        if (waking) {
            // What was left at the pause could leave no room for this chunk. Flushed only now, because Android
            // can put off a flush made right after a pause. The fresh silence covers chunks that come late.
            track.flush()
            track.write(ByteArray(CUSHION_BYTES), 0, CUSHION_BYTES, AudioTrack.WRITE_NON_BLOCKING)
        }
        // Never waits: what doesn't fit is dropped, so the sound stays live.
        track.write(bytes, offset, length, AudioTrack.WRITE_NON_BLOCKING)
        if (waking) {
            track.play()
            handler.postDelayed(::restWhenQuiet, HeadsetRest.REST_AFTER_MS)
        }
    }

    /** On a timer while the track plays, so it also rests when chunks stop coming. */
    @Synchronized
    private fun restWhenQuiet() {
        if (stopped) return
        val left = rest.check(SystemClock.uptimeMillis())
        if (left > 0) handler.postDelayed(::restWhenQuiet, left) else track.pause()
    }

    override fun end(sha256: String?) = stop(tellComputer = false)

    override fun cancel() = stop(tellComputer = false)

    /** Safe from any thread. */
    @Synchronized
    fun stop(tellComputer: Boolean, reason: String? = null) {
        if (stopped) return
        stopped = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeListener?.let { runCatching { audio.removeOnModeChangedListener(it) } }
        }
        handler.removeCallbacksAndMessages(null)
        watcher.quitSafely()
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
        focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
        if (tellComputer && !connection.closed) {
            val stop = JSONObject().put("t", PhoneHeadset.STOP)
            if (reason != null) stop.put("reason", reason)
            connection.send(stop)
        }
        onEnd(this, null)
    }

    companion object {
        private const val CALL_POLL_MS = 250L
        /** 60 ms, half the buffer: as much room for late chunks as for early ones. */
        private const val CUSHION_BYTES = PhoneHeadset.BUFFER_BYTES / 2
    }
}

/** The media foreground service that keeps the computer's sound playing with the screen off. */
class PhoneHeadsetService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PhoneHeadset.stop(applicationContext)
            stopSelf()
            return START_NOT_STICKY
        }
        val session = PhoneHeadset.live
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        try {
            ServiceCompat.startForeground(
                this,
                PhoneHeadset.LIVE_NOTIFICATION,
                PhoneHeadset.liveNotification(this, session?.connection?.peerName ?: "a computer", session?.calling ?: false),
                type,
            )
            running = true
        } catch (e: Exception) {
            // The link's own service keeps CalmOS running; the sound plays on without this one.
            Log.w(TAG, "Could not go to the foreground", e)
        }
        if (session == null || !running) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PhoneHeadsetService"
        const val ACTION_STOP = "stop"
        @Volatile internal var running = false
            private set
    }
}

object PhoneHeadsetTile {
    fun refresh(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching { TileService.requestListeningState(context, ComponentName(context, PhoneHeadsetTileService::class.java)) }
    }
}

/** Quick Settings tile "Computer sound": a tap asks the computer to play here, or stops it. */
@RequiresApi(Build.VERSION_CODES.N)
class PhoneHeadsetTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val state = PhoneHeadset.state.value
        val target = PhoneHeadset.eligible(this).firstOrNull()
        tile.state = when {
            state is PhoneHeadset.State.On -> Tile.STATE_ACTIVE
            target != null -> Tile.STATE_INACTIVE
            else -> Tile.STATE_UNAVAILABLE
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_hi_headphones)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (state) {
                is PhoneHeadset.State.On -> if (state.calling) "Paused for a call" else state.computer
                PhoneHeadset.State.Off -> target?.peerName ?: "No computer"
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        PhoneHeadset.ask(this, PhoneHeadset.state.value == PhoneHeadset.State.Off)
        onStartListening()
    }
}
