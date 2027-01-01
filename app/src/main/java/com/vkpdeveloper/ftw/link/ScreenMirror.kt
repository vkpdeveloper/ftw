package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.R
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * `screen`: the phone's screen on the computer. Android asks the person on
 * the phone for consent every session. It is view only unless Control from
 * computers is on ([LinkControl]) for the computer that started the share;
 * then that computer may also tap and type on the phone until the share ends.
 *
 * Video goes out as one stream of H.264 access units, each chunk led by an
 * 8-byte header (flags, then 7 bytes of presentation time in microseconds).
 * When the computer falls behind, frames are dropped up to the next key frame
 * instead of queueing ([LiveVideoGate]).
 */
object ScreenMirror {
    internal const val CHANNEL = "link_screen"
    private const val ASK_NOTIFICATION = 0x11_53
    internal const val NOTIFICATION = 0x11_54

    /**
     * A computer's screen.start waiting for consent. [follow]: the stream turns
     * with the phone. [bitrate]: what the computer asked for, 0 for the phone's own pick.
     * [lowLatency]: the low-latency encoder test mode ([LowLatencyEncoder]).
     * [startBitrate]: where adaptive bit rate starts under [bitrate], 0 for at it ([LiveBitrate.startRate]).
     * [tests]: the other test switches ([MirrorTests]).
     */
    internal class Request(
        val connection: LinkConnection,
        val id: Int,
        val maxSize: Int,
        val follow: Boolean = false,
        val bitrate: Int = 0,
        val lowLatency: Boolean = false,
        val startBitrate: Int = 0,
        val tests: MirrorTests.Switches = MirrorTests.Switches(),
    ) {
        /** This share comes with control: [LinkControl.availableFor] held when the phone asked for consent. */
        @Volatile var control = false
    }

    @Volatile internal var request: Request? = null
    @Volatile internal var running: Session? = null

    fun start(
        context: Context,
        connection: LinkConnection,
        id: Int,
        maxSize: Int,
        follow: Boolean = false,
        bitrate: Int = 0,
        lowLatency: Boolean = false,
        startBitrate: Int = 0,
        tests: MirrorTests.Switches = MirrorTests.Switches(),
    ) {
        // A new share replaces one held for a computer to come back: it asks for consent again.
        if (running?.held == true) stop(context)
        // Android records one screen at a time: a hand recording the person started keeps it.
        if (DevRecorder.holdsScreen()) throw LinkError.busy(DevRecordRules.RECORDING_BUSY)
        if (running != null || request != null) throw LinkError.busy("The screen is already shared")
        val app = context.applicationContext
        request = Request(connection, id, maxSize.coerceIn(MIN_SIZE, MAX_SIZE), follow, bitrate.coerceAtLeast(0), lowLatency, startBitrate.coerceAtLeast(0), tests)
        val consent = Intent(app, ScreenConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android may refuse to open it from the background; the notification is the way in then.
        showAsk(app, connection.peerName, consent)
        runCatching { app.startActivity(consent) }
    }

    fun stop(context: Context) {
        val waiting = request
        request = null
        if (waiting != null) ScreenConsentTap.disarmed()
        waiting?.connection?.replyError(waiting.id, LinkError.denied("Stopped"))
        context.getSystemService(NotificationManager::class.java).cancel(ASK_NOTIFICATION)
        running?.stop(notify = false)
    }

    /**
     * `screen.set`: a new size, bit rate, keep-awake or encoder mode for the
     * share [connection] runs. Replies with the frame size the stream switches to.
     */
    fun set(connection: LinkConnection, m: JSONObject): JSONObject {
        val session = running?.takeIf { it.connection === connection } ?: throw LinkError.denied("Show the phone's screen on this computer first")
        val maxSize = m.optInt("maxSize", 0).takeIf { m.has("maxSize") && it > 0 }
        val bitrate = m.optInt("bitrate", 0).takeIf { m.has("bitrate") && it > 0 }
        val (w, h) = session.retarget(maxSize, bitrate)
        val reply = JSONObject().put("width", w).put("height", h)
        if (m.has("awake")) reply.put("awake", LinkControl.keepAwake(session, m.optBoolean("awake")))
        if (m.has(VideoPause.PARAM)) {
            reply.put(VideoPause.PARAM, session.pause(m.optBoolean(VideoPause.PARAM)))
            LinkControl.onPaused(session, m.optBoolean(VideoPause.PARAM))
        }
        if (m.has(LowLatencyEncoder.PARAM)) reply.put(LowLatencyEncoder.PARAM, session.lowLatency(m.optBoolean(LowLatencyEncoder.PARAM)))
        if (m.has(LiveTargets.PARAM)) reply.put(LiveTargets.PARAM, session.interactive(m.optBoolean(LiveTargets.PARAM)))
        if (m.has(ScreenStats.PARAM)) reply.put(ScreenStats.PARAM, session.stats(m.optBoolean(ScreenStats.PARAM)))
        if (m.has(MirrorTests.FRAME_RATE)) reply.put(MirrorTests.FRAME_RATE, session.useFrameRate60(m.optBoolean(MirrorTests.FRAME_RATE)))
        if (m.has(MirrorTests.THREADS)) reply.put(MirrorTests.THREADS, session.useThreadBoost(m.optBoolean(MirrorTests.THREADS)))
        if (m.has(MirrorTests.THERMAL)) reply.put(MirrorTests.THERMAL, session.useThermal(m.optBoolean(MirrorTests.THERMAL)))
        return reply
    }

    /** `screen.key`: the computer lost its picture and wants a key frame to start again from. */
    fun keyFrame(connection: LinkConnection) {
        running?.takeIf { it.connection === connection }?.wantKey()
    }

    /** Stops the share if [connection] owns it, or if it is held for [connection]'s computer. */
    fun stopFor(context: Context, connection: LinkConnection) {
        val share = running
        val heldFor = share?.takeIf { it.held }?.heldFor
        if (request?.connection === connection || share?.connection === connection || (heldFor != null && heldFor == connection.fingerprint)) stop(context)
    }

    /**
     * [connection] closed. A consent it was waiting on is withdrawn. A share
     * it carried is held for its computer to take back ([ShareHold]) when that
     * computer can, is still paired and may still see the screen; otherwise
     * it stops as before.
     */
    fun onConnectionClosed(context: Context, connection: LinkConnection) {
        if (request?.connection === connection) return stop(context)
        val session = running ?: return
        if (session.connection !== connection || session.held) return
        if (!mayHold(context, connection) || !session.hold()) stop(context)
    }

    private fun mayHold(context: Context, connection: LinkConnection): Boolean {
        LinkPeers.ensureLoaded(context)
        return LinkPeers.peers.value.any { it.fingerprint == connection.fingerprint } &&
            LinkPermissions.allows(context, connection.fingerprint, ShareHold.REQUEST)
    }

    /** Every computer is gone: a share stops, unless it is held for its computer to come back. */
    fun stopUnlessHeld(context: Context) {
        if (running?.held != true) stop(context)
    }

    /** A computer connected: a share held for another computer stops, as that one did not come back first. */
    fun onSessionStarted(context: Context, connection: LinkConnection) {
        if (running?.waitsForOther(connection.fingerprint) == true) stop(context)
    }

    /**
     * `screen.resume`: the computer whose share was held takes it back over
     * [connection], a new connection with the same paired key. The share goes
     * on under a new stream, led by a key frame from a new encoder, with no
     * new consent. Control comes back only as a new share's would, and only
     * if it had control when it dropped; sound waits for the computer to ask
     * again. Replies itself, before any frame of the new stream.
     */
    fun resume(context: Context, connection: LinkConnection, id: Int, m: JSONObject) {
        val session = running ?: throw LinkError.notFound(ShareHold.NOTHING)
        val stream = if (m.has("stream")) m.optInt("stream") else null
        val old = session.connection
        // The computer came back before the phone saw its old connection drop: that one is stale.
        val stale = old !== connection && !old.closed && !session.held && old.fingerprint == connection.fingerprint && stream == session.stream
        if (stale && !session.hold()) throw LinkError.notFound(ShareHold.NOTHING)
        if (session.expired()) {
            stop(context)
            throw LinkError.notFound(ShareHold.NOTHING)
        }
        val held = session.resume(connection, stream)
        val controlled = ShareHold.resumedControl(held.control, LinkControl.availableFor(context, connection)) &&
            LinkControl.onMirrorStarted(context, session, control = true)
        showShare(context, session)
        val reply = JSONObject().put("stream", session.stream).put("width", session.width).put("height", session.height).put("codec", "avc")
            .put("control", controlled).put("keyFrames", true).put("touch", LinkControl.canHoldFinger())
            .put(LowLatencyEncoder.PARAM, session.lowLatencyInUse)
            .put(MirrorTests.FRAME_RATE, session.frameRate60)
            .put(MirrorTests.THREADS, session.threadsBoosted)
            .put(MirrorTests.THERMAL, session.thermalOn)
        connection.reply(id, ShareProtection.addTo(reply, context, connection))
        // It controlled the phone before the drop and may not now: the computer offers no input.
        if (held.control && !controlled) connection.send(JSONObject().put("t", "control.state").put("on", false))
        session.go()
        if (stale) runCatching { old.close() }
    }

    internal fun consentResult(context: Context, granted: Boolean, data: Intent?) {
        context.getSystemService(NotificationManager::class.java).cancel(ASK_NOTIFICATION)
        ScreenConsentTap.disarmed()
        val waiting = request ?: return
        if (!granted || data == null || waiting.connection.closed) {
            request = null
            waiting.connection.replyError(waiting.id, LinkError.denied("Screen sharing was not allowed on the phone"))
            return
        }
        val intent = Intent(context, ScreenMirrorService::class.java).putExtra(ScreenMirrorService.EXTRA_DATA, data)
        // The consent screen is in front, so a foreground service may start.
        runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure {
            request = null
            waiting.connection.replyError(waiting.id, LinkError.failed("Could not start sharing"))
        }
    }

    /**
     * Android's consent for the entire screen. From Android 14 the person may
     * otherwise pick one app, and the share then goes black whenever that app
     * is not on the screen, while control and the nav buttons act on the whole
     * phone. Android may still offer one app on some phones; [Session] says so.
     */
    internal fun captureIntent(manager: MediaProjectionManager): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }

    internal fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Screen sharing", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun showAsk(context: Context, from: String, consent: Intent) {
        ensureChannel(context)
        val open = PendingIntent.getActivity(context, 0, consent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Show your screen on $from?")
            .setContentText("Tap to choose")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ASK_NOTIFICATION, notification) }
    }

    /**
     * The one notification of a running share, for as long as it runs: which
     * computer sees the screen, and whether it controls the phone. Stop
     * sharing ends the share and control with it; Stop control, while there
     * is control, leaves the computer seeing the screen. Swiping it away
     * (Android 14+ allows that) puts it back.
     */
    internal fun notification(context: Context, to: String, controlled: Boolean = false, reconnecting: Boolean = false): android.app.Notification {
        ensureChannel(context)
        fun action(code: Int, name: String) = PendingIntent.getService(
            context,
            code,
            Intent(context, ScreenMirrorService::class.java).setAction(name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(if (reconnecting) holdTitle(to) else shareTitle(to, controlled))
            .setContentText(if (reconnecting) HOLD_TEXT else shareText(controlled))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .setDeleteIntent(action(3, ScreenMirrorService.ACTION_SHOW))
        if (reconnecting) return builder.addAction(0, "Stop sharing", action(1, ScreenMirrorService.ACTION_STOP)).build()
        if (controlled) builder.addAction(0, "Stop control", action(2, ScreenMirrorService.ACTION_STOP_CONTROL))
        return builder.addAction(0, if (controlled) "Stop sharing" else "Stop", action(1, ScreenMirrorService.ACTION_STOP)).build()
    }

    /** Shows [session]'s notification as it is now: controlled, view only, or held while its computer reconnects. */
    internal fun showShare(context: Context, session: Session) {
        val reconnecting = session.held
        val controlled = !reconnecting && LinkControl.controlling(session)
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION, notification(context, session.connection.peerName, controlled, reconnecting))
        }
    }

    /** The computer's name for the notification, or a stand-in when it has none. */
    internal fun shareName(to: String): String = to.trim().ifEmpty { "Your computer" }

    internal fun shareTitle(to: String, controlled: Boolean): String =
        if (controlled) "${shareName(to)} is controlling this phone" else "${shareName(to)} can see this phone's screen"

    internal fun shareText(controlled: Boolean): String =
        if (controlled) "It can see the screen and tap and type on it." else "It can see the screen but can't control it."

    /** While a share is held for its computer to come back ([ShareHold]). */
    internal fun holdTitle(to: String): String = "Reconnecting to ${shareName(to)}…"

    internal const val HOLD_TEXT = "Sharing is paused: nothing is shown or controlled. It stops if the computer isn't back in 25 seconds."

    /**
     * Whether the share's notification can show: notifications on for ftw and the
     * sharing channel not turned off. Control needs it, so the person always sees
     * who controls the phone and can stop it.
     */
    internal fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        ensureChannel(context)
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** `screen.state` reasons: why the picture can't show the phone's screen right now. */
    const val HIDDEN_OFF = "off"
    const val HIDDEN_ONE_APP = "one_app"
    const val HIDDEN_APP_LOCK = "app_lock"

    /**
     * Why the share can't show the screen, or null while it can. [interactive]:
     * the screen is on. [contentVisible]: Android says the captured content is
     * on the screen (Android 14+; it goes false for a share of one app whose app
     * is off the screen). [appLock]: ftw's own app lock screen, a secure window
     * Android blacks out, is on top.
     */
    fun hiddenReason(interactive: Boolean, contentVisible: Boolean, appLock: Boolean): String? = when {
        !interactive -> HIDDEN_OFF
        appLock -> HIDDEN_APP_LOCK
        !contentVisible -> HIDDEN_ONE_APP
        else -> null
    }

    @Volatile private var appLockOnTop = false

    /** ftw's app lock screen shows or goes; it keeps out of captures, so the computer says why it sees black. Main thread. */
    fun appLockShowing(showing: Boolean) {
        appLockOnTop = showing
        running?.updateHidden()
    }

    /** Seconds between the key frames the encoder makes on its own. */
    internal const val KEY_FRAME_SECONDS = 2

    /**
     * The same for a computer that asks for key frames (`screen.key`) whenever
     * it needs one: only a rare safety net. On a still screen a key frame is
     * most of what goes out, so the fewer the better.
     */
    internal const val ASKED_KEY_FRAME_SECONDS = 60

    /**
     * A still screen's last picture is sent again this often (microseconds), so
     * a computer that lost its picture gets one, and a key frame asked of a still
     * screen comes out. Each one wakes the phone's Wi-Fi and the computer's ack,
     * so once a second.
     */
    internal const val REPEAT_US = 1_000_000L

    /** Long sides, in pixels, a computer may ask for. */
    const val MIN_SIZE = 320
    const val MAX_SIZE = 1920

    /** The size and bit rate the encoder runs at. */
    internal data class Target(val width: Int, val height: Int, val bitrate: Int)

    /** One running share: projection, encoder and the thread that sends its output. */
    internal class Session(
        private val context: Context,
        connection: LinkConnection,
        internal val projection: MediaProjection,
        private val onEnd: () -> Unit,
    ) {
        /** The computer's connection the share runs over; a new one from the same computer after a resume. */
        @Volatile var connection: LinkConnection = connection
            private set
        /** The connection dropped and the share waits for its computer ([ShareHold]). */
        private val holds = ShareHold()
        /** Held: no encoder runs and nothing is sent. Cleared by [go]. */
        @Volatile private var paused = false
        /** The reply announcing the stream went out ([run]): only then can the computer resume it. */
        @Volatile private var started = false
        /** The drain thread waits on this while [paused]. */
        private val wake = Object()
        /** Held since the drain thread last looked: it starts a new encoder before frames flow again. */
        private val reopen = AtomicBoolean(false)
        private var codec: MediaCodec? = null
        private var input: Surface? = null
        private var display: VirtualDisplay? = null
        private var densityDpi = 0
        @Volatile private var stopped = false
        var stream = 0
            private set
        @Volatile var width = 0
            private set
        @Volatile var height = 0
            private set
        @Volatile private var bitrate = 0
        /** What the running encoder runs at: [bitrate], or less while [LiveBitrate] holds it down. Drain thread. */
        @Volatile private var liveBitrate = 0
        @Volatile private var maxSize = 1280
        /** What the computer asked for, 0 for the phone's own pick. */
        @Volatile private var askedBitrate = 0
        /** What the encoder started at, under [bitrate] on a link the computer said is slow; [LiveBitrate] climbs from there. */
        @Volatile private var startRate = 0
        /** The stream turns with the phone, instead of showing a turned phone letterboxed. */
        private var follow = false
        /** The screen as it was when the share began, for a share that does not turn. */
        private var startW = 0
        private var startH = 0
        /** A new size or bit rate for the drain thread to switch the encoder to. */
        private val pending = AtomicReference<Target?>(null)
        private val keyWanted = AtomicBoolean(false)
        private val keyAsks = KeyFrameAsks()
        /** The picture paused while the computer's window is out of sight or the phone's screen is off. */
        private val videoPause = VideoPause()
        /**
         * Nothing of the picture goes out now: it is paused ([videoPause]) or the
         * share is held. Wi-Fi's locks and the status bar's signal poll are let go
         * meanwhile, so a share nobody watches keeps no radio or timer awake.
         */
        @Volatile var pictureQuiet = false
            private set
        /** Whether the stream's times are on the phone's clock, for `control.touch` with `time`. */
        val clock = StreamClock()
        /** The encoder refused the low-latency settings once; it gets the plain ones from then on. */
        @Volatile private var plain = false
        /** The computer asked for the low-latency encoder test mode ([LowLatencyEncoder]). */
        @Volatile private var lowLatencyAsked = false
        /** The encoder refused the test mode; the usual settings run until the computer asks again. */
        @Volatile private var lowLatencyRefused = false
        /** The running encoder has the test mode's settings. */
        @Volatile var lowLatencyInUse = false
            private set
        /** The person on the computer controls the phone with the pointer on the mirror: tighter targets ([LiveTargets]). */
        @Volatile private var interactiveNow = false
        /** [MirrorTests.FRAME_RATE]: the encoder is told the frame rate it gets. */
        @Volatile var frameRate60 = false
            private set
        /** The running encoder takes [LiveVideo.MAX_FPS], for a computer that controls the phone; [LiveVideo.WATCH_FPS] otherwise. */
        @Volatile private var fastFrames = false
        /** The encoder refused a variable bit rate once; it runs at its own from then on. */
        @Volatile private var variableRefused = false
        /** [MirrorTests.THREADS]: the connection's threads run at display priority now. */
        @Volatile var threadsBoosted = false
            private set
        /** [MirrorTests.THERMAL]: the share eases off as the phone heats up; null while not watched. */
        @Volatile private var heat: Any? = null
        val thermalOn: Boolean get() = heat != null
        /** What heat takes off the share now ([MirrorTests.caps]). */
        @Volatile private var heatCaps = MirrorTests.COOL
        /** The test mode was turned on or off: the drain thread starts a new encoder at the same size. */
        private val rebuild = AtomicBoolean(false)
        /** The computer asked for `screen.stats` ([ScreenStats]). */
        @Volatile private var statsOn = false
        private var turns: DisplayManager.DisplayListener? = null

        /** False while a share of one app (Android 14+) has that app off the screen; control waits for it. */
        @Volatile var contentVisible = true
            private set

        private val main = Handler(Looper.getMainLooper())
        /** The reply announcing [stream] went out, so `screen.state` may follow. Main thread. */
        private var announced = false
        /** The last reason sent in `screen.state`, null while the screen shows. Main thread. */
        private var reported: String? = null
        private var screenSwitch: BroadcastReceiver? = null
        /** A share of one app going out of sight is told only once it stays so, not for a moment's switch. */
        private val settle = Runnable { report(currentHidden()) }
        /** The hold ran out: the share stops. Main thread. */
        private val expire = object : Runnable {
            override fun run() {
                if (expired()) stop(notify = false) else if (holds.holding) main.postDelayed(this, 1_000)
            }
        }

        /** Held for its computer to come back after its connection dropped. */
        val held: Boolean get() = holds.holding

        /** The computer a held share waits for. */
        val heldFor: String? get() = holds.fingerprint

        fun waitsForOther(fingerprint: String): Boolean = holds.otherComputer(fingerprint)

        fun expired(): Boolean = holds.expired(SystemClock.elapsedRealtime())

        /**
         * The connection carrying the share dropped. When its computer can
         * resume ([ShareHold]), the share is held instead of stopped: the
         * projection stays, but nothing reaches the encoder (the virtual
         * display lets go of its surface now; the drain thread releases the
         * encoder), control and sound stop, and the notification says it
         * waits for that computer. False when the share should stop instead.
         */
        fun hold(): Boolean {
            // The connection that dropped.
            val dropped = synchronized(this) {
                if (stopped || !started) return false
                val link = connection
                if (!holds.hold(link.fingerprint, link.remoteFeatures, stream, LinkControl.controlling(this), SystemClock.elapsedRealtime())) return false
                paused = true
                reopen.set(true)
                runCatching { display?.surface = null }
                pictureQuiet = true
                LiveWifi.release(this)
                link
            }
            synchronized(wake) { wake.notifyAll() }
            LinkControl.onMirrorStopped(this)
            MirrorAudio.onMirrorStopped(context, this)
            // Only the watch on the dropped connection: a resume may start a new one before this runs.
            MirrorStatusBar.onMirrorStopped(this, dropped)
            main.post {
                announced = false
                main.removeCallbacks(settle)
                main.removeCallbacks(expire)
                main.postDelayed(expire, ShareHold.HOLD_MS)
            }
            ScreenMirror.showShare(context, this)
            return true
        }

        /**
         * `screen.resume` from [link]: the held share moves to it under a new
         * stream. Throws [LinkError] when it may not. Frames wait for [go],
         * once the reply is out.
         */
        fun resume(link: LinkConnection, asked: Int?): ShareHold.Held {
            synchronized(this) {
                if (stopped) throw LinkError.notFound(ShareHold.NOTHING)
                val h = holds.resume(link.fingerprint, asked, SystemClock.elapsedRealtime())
                connection = link
                stream = link.newStreamId()
                link.openStream(stream)
                // The window that paused the picture went with the old connection: a taken-back share sends again.
                videoPause.wanted = false
                // The thread test ([MirrorTests.THREADS]) boosted the old connection's threads: the new one's now.
                if (threadsBoosted) link.boostThreads(true)
                // A new encoder at the screen as it is now; the reply says its size.
                val target = next()
                pending.set(target)
                width = target.width
                height = target.height
                bitrate = target.bitrate
                return h
            }
        }

        /** After the resume reply: frames flow again, a key frame first, and `screen.state` is told afresh. */
        fun go() {
            main.post {
                main.removeCallbacks(expire)
                reported = null
                announced = true
                updateHidden()
                if (!stopped) MirrorStatusBar.onMirrorStarted(context, this)
            }
            paused = false
            synchronized(wake) { wake.notifyAll() }
        }

        fun begin(
            maxSize: Int,
            follow: Boolean = false,
            askedBitrate: Int = 0,
            lowLatency: Boolean = false,
            startBitrate: Int = 0,
            tests: MirrorTests.Switches = MirrorTests.Switches(),
            control: Boolean = false,
        ) {
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() = stop(notify = true)

                override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                    contentVisible = isVisible
                    updateHidden()
                }
            }, main)
            LiveWifi.hold(context, this)
            val metrics = context.resources.displayMetrics
            // The whole screen, bars included, so the mirror fills its frame and taps land where they look.
            val (realW, realH) = PhoneControlService.realSize(context)
            startW = realW.takeIf { it > 0 } ?: metrics.widthPixels
            startH = realH.takeIf { it > 0 } ?: metrics.heightPixels
            this.maxSize = maxSize
            this.follow = follow
            this.askedBitrate = askedBitrate
            lowLatencyAsked = lowLatency
            frameRate60 = tests.frameRate60
            // The computer asked for control: the first encoder takes the frames control gets, so it need not start again.
            fastFrames = control
            densityDpi = metrics.densityDpi
            val target = target(startW, startH, maxSize, askedBitrate)
            // Over a relayed link (startBitrate, from the computer) the encoder starts lower; adaptive bit rate climbs back.
            val start = LiveBitrate.startRate(target.bitrate, startBitrate, LiveBitrate.on(connection.remoteFeatures))
            val (encoder, surface) = encoder(target.copy(bitrate = start))
            codec = encoder
            input = surface
            width = target.width
            height = target.height
            bitrate = target.bitrate
            liveBitrate = start
            startRate = start
            display = projection.createVirtualDisplay(
                "calmos-mirror",
                target.width,
                target.height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null,
            )
            if (follow) {
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = Unit
                    override fun onDisplayRemoved(displayId: Int) = Unit
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) refit()
                    }
                }
                context.getSystemService(DisplayManager::class.java).registerDisplayListener(listener, Handler(Looper.getMainLooper()))
                turns = listener
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = updateHidden()
            }
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
            runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
                .onSuccess { screenSwitch = receiver }
            stream = connection.newStreamId()
            connection.openStream(stream)
            if (tests.threadBoost) useThreadBoost(true)
            if (tests.thermal) useThermal(true)
        }

        private fun currentHidden(): String? {
            val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive ?: true
            return hiddenReason(interactive, contentVisible, appLockOnTop)
        }

        /** Tells the computer, with `screen.state`, when the share stops or starts showing the screen. Main thread. */
        fun updateHidden() {
            if (stopped) return
            screenPower()
            if (!announced) return
            main.removeCallbacks(settle)
            val now = currentHidden()
            if (now == HIDDEN_ONE_APP && reported != HIDDEN_ONE_APP) {
                main.postDelayed(settle, SETTLE_MS)
                return
            }
            report(now)
        }

        private fun report(reason: String?) {
            if (stopped || connection.closed || reason == reported) return
            reported = reason
            val message = JSONObject().put("t", "screen.state").put("shown", reason == null)
            if (reason != null) message.put("reason", reason)
            // The screen is off: the picture pauses with it ([screenPower]), so the computer stops watching the link as live.
            if (reason == HIDDEN_OFF) message.put(VideoPause.PARAM, true)
            connection.send(message)
        }

        /**
         * The phone's screen went off or came on: the picture pauses while it is
         * off, as for a window out of sight, and goes on with a key frame when it
         * comes on. Main thread.
         */
        private fun screenPower() {
            val off = context.getSystemService(PowerManager::class.java)?.isInteractive == false
            if (off == videoPause.screenOff) return
            videoPause.screenOff = off
            synchronized(wake) { wake.notifyAll() }
        }

        /**
         * A new long side or bit rate from the computer; null keeps what runs.
         * Returns the frame size the stream switches to; the encoder switches on
         * the drain thread, with a key frame and new parameter sets first.
         */
        fun retarget(maxSize: Int?, bitrate: Int?): Pair<Int, Int> {
            if (maxSize != null) this.maxSize = maxSize.coerceIn(MIN_SIZE, MAX_SIZE)
            if (bitrate != null) askedBitrate = bitrate
            val next = next()
            if (next != Target(width, height, this.bitrate)) pending.set(next)
            return next.width to next.height
        }

        /**
         * Turns the low-latency encoder test mode on or off; the encoder restarts
         * at the same size on the drain thread. Returns what was asked; an
         * encoder that refuses the mode still falls back to the usual settings.
         */
        fun lowLatency(on: Boolean): Boolean {
            if (on != lowLatencyAsked || (on && !lowLatencyInUse)) {
                lowLatencyAsked = on
                if (on) lowLatencyRefused = false
                rebuild.set(true)
            }
            return on
        }

        /** `screen.set` with `interactive`: the drain thread takes the targets from the next frame. Returns what was asked. */
        fun interactive(on: Boolean): Boolean {
            interactiveNow = on
            return on
        }

        /** `screen.stats` every 2 s while [on]; returns what was asked. */
        fun stats(on: Boolean): Boolean {
            statsOn = on
            return on
        }

        /** [MirrorTests.FRAME_RATE] on or off: the encoder restarts at the same size. Returns what was asked. */
        fun useFrameRate60(on: Boolean): Boolean {
            if (on != frameRate60) {
                frameRate60 = on
                rebuild.set(true)
            }
            return on
        }

        /** [MirrorTests.THREADS] on or off, at once. Returns whether the threads are boosted now. */
        @Synchronized
        fun useThreadBoost(on: Boolean): Boolean {
            val now = on && !stopped
            connection.boostThreads(now)
            threadsBoosted = now
            return now
        }

        /** [MirrorTests.THERMAL] on or off. Returns whether it watches the heat now: false before Android 10. */
        @Synchronized
        fun useThermal(on: Boolean): Boolean {
            if (on && !stopped && heat == null) {
                heat = MirrorTests.watchHeat(context) { status -> main.post { onHeat(status) } }
            } else if (!on && heat != null) {
                MirrorTests.stopWatchingHeat(context, heat)
                heat = null
                main.post { onHeat(null) }
            }
            return heat != null
        }

        /** A new thermal status, or null once no longer watched: new caps go to the drain thread. Main thread. */
        private fun onHeat(status: Int?) {
            if (stopped) return
            val caps = if (status == null || heat == null) MirrorTests.COOL else MirrorTests.caps(status)
            if (caps == heatCaps) return
            val fps = caps.maxFps != heatCaps.maxFps
            Log.i("ScreenMirror", "Thermal status $status: $caps")
            heatCaps = caps
            pending.set(next())
            // A new frame rate cap needs a new encoder.
            if (fps) rebuild.set(true)
        }

        /** Frames a second the encoder takes: more while a computer controls the phone, under any thermal cap. */
        private fun maxFps(): Int = minOf(heatCaps.maxFps ?: LiveVideo.MAX_FPS, LiveVideo.maxFps(fastFrames))

        /** The phone turned: a share that follows it gets a frame of the turned screen. */
        private fun refit() {
            if (stopped) return
            val next = next()
            if (next.width != width || next.height != height) pending.set(next)
        }

        private fun next(): Target {
            val (realW, realH) = if (follow) PhoneControlService.realSize(context) else startW to startH
            val caps = heatCaps
            val size = caps.size(maxSize)
            val asked = if (realW > 0 && realH > 0) target(realW, realH, size, askedBitrate) else target(startW, startH, size, askedBitrate)
            return asked.copy(bitrate = caps.rate(asked.bitrate))
        }

        private fun encoder(target: Target): Pair<MediaCodec, Surface> {
            lowLatencyInUse = false
            if (lowLatencyAsked && !lowLatencyRefused && !plain) {
                try {
                    return lowLatencyEncoder(target).also { lowLatencyInUse = true }
                } catch (e: Exception) {
                    Log.w("ScreenMirror", "The encoder refused the low-latency test settings; using the usual ones", e)
                    lowLatencyRefused = true
                }
            }
            if (!plain) {
                try {
                    return encoder(target, tuned = true)
                } catch (e: Exception) {
                    Log.w("ScreenMirror", "The encoder refused the low-latency settings; using the plain ones", e)
                    plain = true
                }
            }
            return encoder(target, tuned = false)
        }

        /**
         * The test mode: a hardware encoder where the phone has one, with
         * [LowLatencyEncoder]'s settings on top of the tuned ones.
         */
        private fun lowLatencyEncoder(target: Target): Pair<MediaCodec, Surface> {
            val mime = MediaFormat.MIMETYPE_VIDEO_AVC
            val name = LowLatencyEncoder.pick(LowLatencyEncoder.installed, mime)
            val encoder = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(mime)
            val settings = try {
                val plan = LowLatencyEncoder.planFor(
                    encoder.codecInfo,
                    mime,
                    target.width,
                    target.height,
                    maxFps(),
                    keySeconds = keyFrameSeconds(LiveVideoGate.FEATURE in connection.remoteFeatures),
                )
                Log.i("ScreenMirror", "Low-latency test encoder ${encoder.name}: $plan")
                format(target, tuned = true, variable = variableRate(encoder)).also { LowLatencyEncoder.apply(it, plan) }
            } catch (e: Exception) {
                runCatching { encoder.release() }
                throw e
            }
            return open(encoder, settings)
        }

        /**
         * [tuned]: real-time priority, low latency, a level that fits and a
         * variable bit rate where the encoder has one; otherwise the settings
         * from before. An encoder that refuses the variable rate gets the rest
         * of the tuned settings without it.
         */
        private fun encoder(target: Target, tuned: Boolean): Pair<MediaCodec, Surface> {
            if (tuned && !variableRefused) {
                val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val variable = variableRate(encoder)
                try {
                    return open(encoder, format(target, tuned = true, variable = variable))
                } catch (e: Exception) {
                    if (!variable) throw e
                    Log.w("ScreenMirror", "The encoder refused a variable bit rate; using its own", e)
                    variableRefused = true
                }
            }
            return open(MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC), format(target, tuned))
        }

        /** Whether [encoder] is to run at a variable bit rate: it has one, and did not refuse it before. */
        private fun variableRate(encoder: MediaCodec): Boolean =
            !variableRefused && runCatching { LiveVideo.hasVariableRate(encoder.codecInfo, MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrDefault(false)

        /** [variable]: a variable bit rate, so a still screen costs next to nothing where a constant one pads it out. */
        private fun format(target: Target, tuned: Boolean, variable: Boolean = false): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, target.width, target.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, target.bitrate)
                if (variable) setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger(MediaFormat.KEY_FRAME_RATE, MirrorTests.frameRate(frameRate60, tuned, maxFps()))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameSeconds(LiveVideoGate.FEATURE in connection.remoteFeatures))
                // A still screen still sends a frame now and then, so a computer that joins late sees it.
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_US)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                if (tuned) {
                    setInteger(MediaFormat.KEY_LEVEL, LiveVideo.avcLevel(target.width, target.height, maxFps()))
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setInteger(MediaFormat.KEY_LATENCY, 1)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, maxFps().toFloat())
                        // Baseline has none already; said outright for encoders that pick another profile.
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                } else {
                    setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
                }
            }

        /** Configures and starts [encoder] with [format]; releases it if that fails. */
        private fun open(encoder: MediaCodec, format: MediaFormat): Pair<MediaCodec, Surface> {
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = encoder.createInputSurface()
                encoder.start()
                return encoder to surface
            } catch (e: Exception) {
                runCatching { encoder.release() }
                throw e
            }
        }

        /**
         * Switches to a new encoder at [target]. The virtual display stays (Android
         * 14+ allows one per projection) and is resized and pointed at the new
         * encoder's surface. On the drain thread.
         */
        @Synchronized
        private fun switchTo(target: Target): Boolean {
            if (stopped) return false
            val virtual = display ?: return false
            return try {
                virtual.surface = null
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { input?.release() }
                codec = null
                input = null
                fastFrames = LinkControl.controlling(this)
                val (encoder, surface) = encoder(target)
                codec = encoder
                input = surface
                virtual.resize(target.width, target.height, densityDpi)
                virtual.surface = surface
                width = target.width
                height = target.height
                bitrate = target.bitrate
                liveBitrate = target.bitrate
                true
            } catch (e: Exception) {
                Log.w("ScreenMirror", "Could not switch the stream to ${target.width}x${target.height}", e)
                false
            }
        }

        /** Only the bit rate changes: the running encoder takes it, with no restart. On the drain thread. */
        @Synchronized
        private fun retune(next: Target): Boolean {
            if (stopped) return false
            val encoder = codec ?: return false
            if (next.bitrate == bitrate) return true
            return try {
                encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, next.bitrate) })
                bitrate = next.bitrate
                liveBitrate = next.bitrate
                true
            } catch (e: Exception) {
                Log.w("ScreenMirror", "Could not change the bit rate in place", e)
                false
            }
        }

        /**
         * The computer's window is out of sight ([on]) or shows again: the drain
         * thread lets go of the encoder, or starts a new one that begins with a
         * key frame. Returns what was asked.
         */
        fun pause(on: Boolean): Boolean {
            videoPause.wanted = on
            synchronized(wake) { wake.notifyAll() }
            return on
        }

        /**
         * The picture stops ([on]) or starts going out: Wi-Fi's locks are held
         * only while it goes out, the status bar polls only then, and silent
         * sound capture may stop meanwhile. Drain thread.
         */
        @Synchronized
        private fun quiet(on: Boolean) {
            // Held meanwhile: it goes live again only once taken back.
            if (stopped || (!on && paused)) return
            pictureQuiet = on
            if (on) LiveWifi.release(this) else LiveWifi.hold(context, this)
            MirrorStatusBar.onMirrorPaused(this)
            MirrorAudio.onMirrorPaused(this)
        }

        /**
         * Paused: the virtual display loses its surface, so nothing is drawn for
         * the share, and the encoder is let go. The display, the projection and
         * with them the sound's capture stay. On the drain thread.
         */
        @Synchronized
        private fun shelve() {
            if (stopped) return
            runCatching { display?.surface = null }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { input?.release() }
            codec = null
            input = null
        }

        /** The computer wants a key frame; the drain thread asks the encoder. */
        fun wantKey() {
            if (keyAsks.take(SystemClock.elapsedRealtime())) keyWanted.set(true)
        }

        /** After the reply that announces [stream], so no chunk arrives before it. */
        fun run() {
            if (codec == null) return
            started = true
            Thread({ drain() }, "link-screen").start()
            main.post {
                announced = true
                updateHidden()
                if (!stopped) MirrorStatusBar.onMirrorStarted(context, this)
            }
        }

        private fun drain() {
            // Frames wait on this thread between the encoder and the socket: keep it ahead of background work.
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            val info = MediaCodec.BufferInfo()
            var gate = LiveVideoGate()
            var adapt = LiveBitrate()
            val stats = ScreenStats()
            val radio = RadioAwake()
            val stall = KeyStall()
            val sharpen = StillSharpen()
            adapt.startAt(startRate, bitrate)
            val chunk = ByteArray(LinkWire.MAX_CHUNK)
            while (!stopped) {
                if (paused || reopen.get() || connection.closed) {
                    if (!idle()) break
                    gate = LiveVideoGate()
                    adapt = LiveBitrate()
                    sharpen.reset()
                    stall.restarted(SystemClock.elapsedRealtime())
                    // Back over a new connection: live again, unless the phone's screen is still off.
                    if (!videoPause.target) quiet(false)
                    continue
                }
                when (videoPause.change()) {
                    true -> {
                        shelve()
                        quiet(true)
                    }
                    // A new encoder at the size and bit rate asked meanwhile: parameter sets and a key frame first.
                    false -> {
                        keyWanted.set(false)
                        rebuild.set(true)
                        quiet(false)
                    }
                    null -> Unit
                }
                if (videoPause.paused) {
                    // Nothing to send: sleep until the pause ends, the share is held or it stops, each of which wakes it.
                    synchronized(wake) {
                        if (!stopped && !paused && !reopen.get() && !connection.closed && videoPause.target) wake.wait(PAUSED_WAIT_MS)
                    }
                    continue
                }
                val link = connection
                val turn = SystemClock.elapsedRealtime()
                // While the person controls the phone, nothing goes 30 ms without something sent: its Wi-Fi stays awake.
                if (radio.due(turn, interactiveNow, RadioAwake.FEATURE in link.remoteFeatures)) link.send(RadioAwake.message())
                if (statsOn) {
                    stats.due(
                        turn,
                        liveBitrate,
                        link.unacked(stream),
                        radio = {
                            val (net, rssi) = PhoneLan.network(context)
                            ScreenStats.Radio(radio.on, LiveWifi.heldModes(), LiveWifi.inFront(context), net, rssi)
                        },
                        video = { ScreenStats.Video(stall.idleMs(turn), gate.held) },
                    )?.let { link.send(it) }
                } else {
                    stats.reset()
                }
                // A key frame is wanted and the encoder gives nothing (a still screen it does not repeat): a new one starts with the screen as it is.
                val drained = LiveVideoGate.caughtUp(link.unacked(stream), liveBitrate, LiveTargets.of(interactiveNow).dropMs)
                if (stall.due(turn, gate.held, drained)) rebuild.set(true)
                // Control began or ended: a new encoder at the frame rate that goes with it.
                if (LinkControl.controlling(this) != fastFrames) rebuild.set(true)
                val fresh = rebuild.getAndSet(false)
                val next = pending.getAndSet(null) ?: if (fresh) Target(width, height, bitrate) else null
                if (next != null) {
                    val sameSize = next.width == width && next.height == height
                    if (fresh || !(sameSize && retune(next))) {
                        if (!switchTo(next)) break
                        gate.reset()
                        sharpen.reset()
                        stall.restarted(SystemClock.elapsedRealtime())
                    }
                }
                val encoder = codec ?: break
                val adaptive = LiveBitrate.on(link.remoteFeatures)
                val wanted = if (adaptive) adapt.rate(bitrate) else bitrate
                if (wanted != liveBitrate) setLiveBitrate(encoder, wanted)
                if (keyWanted.getAndSet(false)) {
                    requestKeyFrame(encoder)
                    stall.asked()
                } else if (!gate.held && sharpen.due(turn)) {
                    // The screen stopped moving: the next repeat of it comes out as a sharp key frame.
                    // An encoder that doesn't repeat a still picture sends nothing, so the stall fallback is armed too.
                    requestKeyFrame(encoder)
                    stall.asked()
                }
                val index = try {
                    encoder.dequeueOutputBuffer(info, DEQUEUE_US)
                } catch (e: IllegalStateException) {
                    break
                }
                if (index < 0) continue
                val buffer = encoder.getOutputBuffer(index)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (!config && info.size > 0) {
                    clock.saw(info.presentationTimeUs, StreamClock.nowUs())
                    stall.output(SystemClock.elapsedRealtime(), key)
                }
                if (buffer != null && info.size > 0) {
                    val liveAck = LiveVideoGate.FEATURE in link.remoteFeatures
                    val now = SystemClock.elapsedRealtime()
                    val unacked = link.unacked(stream)
                    val targets = LiveTargets.of(interactiveNow)
                    // The rate the encoder runs at now, not the ceiling: the window is time.
                    val step = gate.step(config, key, info.size, unacked, liveAck, liveBitrate, now, targets.dropMs)
                    if (step.askKey) {
                        requestKeyFrame(encoder)
                        stall.asked()
                    }
                    var sent = 0
                    if (step.send) {
                        buffer.position(info.offset)
                        var left = info.size
                        var first = true
                        while (left > 0) {
                            val take = minOf(left, LinkWire.MAX_CHUNK - HEADER)
                            var flags = 0
                            if (key) flags = flags or 1
                            if (config) flags = flags or 2
                            if (!first) flags = flags or 0x80
                            chunk[0] = flags.toByte()
                            val pts = info.presentationTimeUs
                            for (i in 1..7) chunk[i] = (pts ushr ((7 - i) * 8)).toByte()
                            buffer.get(chunk, HEADER, take)
                            if (!link.sendChunk(stream, chunk, 0, HEADER + take, wait = false)) break
                            left -= take
                            sent += take
                            first = false
                        }
                    }
                    if (sent > 0) radio.sent(now)
                    if (!config && sent == info.size) sharpen.frame(now, key)
                    if (adaptive && !config) adapt.frame(now, unacked, sent, dropped = sent < info.size, ceiling = bitrate, targets = targets)
                    if (!config) stats.frame(dropped = sent < info.size)
                }
                runCatching { encoder.releaseOutputBuffer(index, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            stop(notify = true)
        }

        /**
         * While the share is held, or its dropped connection is being dealt
         * with: no encoder, nothing sent. True once it goes on over a new
         * connection, with a new encoder. False when it stopped, or when a
         * closed connection was neither held nor stopped in time. On the drain thread.
         */
        private fun idle(): Boolean {
            var since = SystemClock.elapsedRealtime()
            while (!stopped && (paused || connection.closed)) {
                if (paused) {
                    dropEncoder()
                    since = SystemClock.elapsedRealtime()
                } else if (SystemClock.elapsedRealtime() - since > CLOSED_WAIT_MS) {
                    return false
                }
                synchronized(wake) {
                    if (!stopped && (paused || connection.closed)) wake.wait(IDLE_WAIT_MS)
                }
            }
            if (stopped) return false
            // Not paused now: the encoder made below sends ([VideoPause.wanted] was cleared by [resume]).
            videoPause.resumed()
            if (reopen.getAndSet(false)) dropEncoder()
            if (codec != null) return true
            return switchTo(pending.getAndSet(null) ?: Target(width, height, bitrate))
        }

        /** Lets go of the encoder while the share is held. On the drain thread. */
        @Synchronized
        private fun dropEncoder() {
            if (codec == null) return
            runCatching { display?.surface = null }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { input?.release() }
            codec = null
            input = null
        }

        /** [LiveBitrate]'s pick for the running encoder, in place. Once per change, even if the encoder refuses it. */
        private fun setLiveBitrate(encoder: MediaCodec, rate: Int) {
            liveBitrate = rate
            try {
                encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate) })
            } catch (e: Exception) {
                Log.w("ScreenMirror", "Could not change the bit rate in place", e)
            }
        }

        private fun requestKeyFrame(encoder: MediaCodec) {
            runCatching { encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        }

        @Synchronized
        fun stop(notify: Boolean) {
            if (stopped) return
            stopped = true
            turns?.let { listener -> runCatching { context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(listener) } }
            turns = null
            screenSwitch?.let { receiver -> runCatching { context.unregisterReceiver(receiver) } }
            screenSwitch = null
            main.removeCallbacks(settle)
            main.removeCallbacks(expire)
            holds.clear()
            synchronized(wake) { wake.notifyAll() }
            heat?.let { MirrorTests.stopWatchingHeat(context, it) }
            heat = null
            if (threadsBoosted) connection.boostThreads(false)
            threadsBoosted = false
            MirrorAudio.onMirrorStopped(context, this)
            MirrorStatusBar.onMirrorStopped(this)
            runCatching { display?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { input?.release() }
            runCatching { projection.stop() }
            LiveWifi.release(this)
            LinkControl.onMirrorStopped(this)
            if (!connection.closed) {
                connection.endStream(stream, null)
                if (notify) connection.send(JSONObject().put("t", "screen.stop"))
            }
            onEnd()
        }

        companion object {
            private const val HEADER = 8
            /** Short, so a new size or a key frame the computer asked for applies within a frame. */
            private const val DEQUEUE_US = 20_000L
            private const val SETTLE_MS = 600L
            /** A closed connection that is neither held nor stopped by then ends the share from the drain thread. */
            private const val CLOSED_WAIT_MS = 2_000L
            private const val IDLE_WAIT_MS = 250L
            /** A paused picture is woken when anything changes; this only bounds a wake that was missed. */
            private const val PAUSED_WAIT_MS = 5_000L
            const val MIN_BITRATE = 500_000
            const val MAX_BITRATE = 12_000_000

            /**
             * Seconds between the encoder's own key frames. A computer that acks live
             * video ([LiveVideoGate.FEATURE]) also asks for a key frame (`screen.key`)
             * whenever it needs one, so for it they are only a rare safety net: a key
             * frame is several times a normal one and lands late, a hitch each time,
             * and on a still screen most of what goes out. Older computers never ask,
             * so they keep one every 2 seconds.
             */
            fun keyFrameSeconds(asksForKeys: Boolean): Int =
                if (asksForKeys) ScreenMirror.ASKED_KEY_FRAME_SECONDS else ScreenMirror.KEY_FRAME_SECONDS

            /** Fits the screen into [maxSize] on its long side, keeping even sizes for the encoder. */
            fun fit(width: Int, height: Int, maxSize: Int): Pair<Int, Int> {
                val scale = minOf(1f, maxSize.toFloat() / maxOf(width, height))
                fun even(v: Float) = ((v / 2f).roundToInt() * 2).coerceAtLeast(2)
                return even(width * scale) to even(height * scale)
            }

            /** The computer's bit rate within sane caps, or the phone's own pick for a [width]×[height] frame. */
            fun bitrateFor(width: Int, height: Int, asked: Int): Int =
                if (asked > 0) asked.coerceIn(MIN_BITRATE, MAX_BITRATE) else (width * height * 4).coerceIn(1_000_000, 8_000_000)

            /** What the encoder runs at for a [screenW]×[screenH] screen. */
            fun target(screenW: Int, screenH: Int, maxSize: Int, asked: Int): Target {
                val (w, h) = fit(screenW, screenH, maxSize.coerceIn(MIN_SIZE, MAX_SIZE))
                return Target(w, h, bitrateFor(w, h, asked))
            }
        }
    }
}

/**
 * Asks on the phone, every session, with Android's own screen capture consent.
 * There is no ask of ours first: the share comes with control when
 * [LinkControl.availableFor] holds for that computer, and is view only otherwise.
 */
class ScreenConsentActivity : Activity() {
    private var projecting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean(PROJECTING) == true) {
            projecting = true
            return
        }
        val waiting = ScreenMirror.request ?: return finish()
        val control = LinkControl.availableFor(this, waiting.connection)
        // The computer may have stopped asking meanwhile.
        if (ScreenMirror.request !== waiting) return finish()
        waiting.control = control
        project()
    }

    private fun project() {
        projecting = true
        // Full build: CalmOS's accessibility service presses "Share screen" for the person.
        if (com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL) ScreenConsentTap.armed()
        val manager = getSystemService(MediaProjectionManager::class.java)
        runCatching { startActivityForResult(ScreenMirror.captureIntent(manager), 1) }.onFailure {
            ScreenMirror.consentResult(this, false, null)
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(PROJECTING, projecting)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        ScreenMirror.consentResult(this, resultCode == RESULT_OK, data)
        finish()
    }

    private companion object {
        const val PROJECTING = "projecting"
    }
}

/** Holds the mediaProjection foreground service Android requires while the screen is captured. */
class ScreenMirrorService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ScreenMirror.stop(this)
                stopSelf()
                return START_NOT_STICKY
            }
            // Stop control: the share goes on, view only, and its notification says so.
            ACTION_STOP_CONTROL -> {
                LinkControl.revoke()
                if (ScreenMirror.running == null) stopSelf(startId)
                return START_NOT_STICKY
            }
            // Swiped away while the share runs: it comes back, so it is always there to see and stop.
            ACTION_SHOW -> {
                val session = ScreenMirror.running
                if (session == null) stopSelf(startId) else ScreenMirror.showShare(this, session)
                return START_NOT_STICKY
            }
        }
        val waiting = ScreenMirror.request
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (waiting == null || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ScreenMirror.request = null
        ScreenConsentTap.disarmed()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        try {
            // Android 14+: foreground first, then the projection.
            ServiceCompat.startForeground(this, ScreenMirror.NOTIFICATION, ScreenMirror.notification(this, waiting.connection.peerName), type)
            val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
                ?: error("No projection")
            val session = ScreenMirror.Session(applicationContext, waiting.connection, projection) {
                ScreenMirror.running = null
                stopSelf()
            }
            ScreenMirror.running = session
            session.begin(waiting.maxSize, waiting.follow, waiting.bitrate, waiting.lowLatency, waiting.startBitrate, waiting.tests, waiting.control && ScreenMirror.canNotify(this))
            val controlled = LinkControl.onMirrorStarted(applicationContext, session, control = waiting.control)
            if (controlled) ScreenMirror.showShare(this, session)
            val reply = JSONObject().put("stream", session.stream).put("width", session.width).put("height", session.height).put("codec", "avc")
                .put("control", controlled).put("keyFrames", true).put("touch", LinkControl.canHoldFinger())
                .put(LowLatencyEncoder.PARAM, session.lowLatencyInUse)
                .put(MirrorTests.FRAME_RATE, session.frameRate60)
                .put(MirrorTests.THREADS, session.threadsBoosted)
                .put(MirrorTests.THERMAL, session.thermalOn)
            waiting.connection.reply(waiting.id, ShareProtection.addTo(reply, applicationContext, waiting.connection))
            // Control was turned off between the consent and now: the computer offers no input.
            if (!controlled && LinkControl.availableFor(applicationContext, waiting.connection)) {
                waiting.connection.send(JSONObject().put("t", "control.state").put("on", false))
            }
            session.run()
        } catch (e: Exception) {
            Log.w("ScreenMirror", "Could not start", e)
            ScreenMirror.running?.stop(notify = false)
            ScreenMirror.running = null
            waiting.connection.replyError(waiting.id, LinkError.failed("Could not start sharing"))
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ScreenMirror.running?.stop(notify = true)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "stop"
        const val ACTION_STOP_CONTROL = "stop_control"
        const val ACTION_SHOW = "show"
    }
}
