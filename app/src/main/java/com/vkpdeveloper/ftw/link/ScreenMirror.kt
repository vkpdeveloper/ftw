package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.R
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * `screen`: the phone's screen on the computer. Android asks the person on
 * the phone for consent every session. It is view only unless Control from
 * computers is on ([LinkControl]) and the person also picked, on the phone,
 * to let that computer control it for this share; then the computer that
 * started the share may also tap and type on the phone until the share ends.
 *
 * Video goes out as one stream of H.264 access units, each chunk led by an
 * 8-byte header (flags, then 7 bytes of presentation time in microseconds).
 * When the computer falls behind, frames are dropped up to the next key frame
 * instead of queueing.
 */
object ScreenMirror {
    private const val CHANNEL = "link_screen"
    private const val ASK_NOTIFICATION = 0x11_53
    internal const val NOTIFICATION = 0x11_54

    /** A computer's screen.start waiting for consent. */
    internal class Request(val connection: LinkConnection, val id: Int, val maxSize: Int) {
        /** The person picked "Show and let … control" for this share on the phone. Show only unless they did. */
        @Volatile var control = false
    }

    @Volatile internal var request: Request? = null
    @Volatile internal var running: Session? = null

    fun start(context: Context, connection: LinkConnection, id: Int, maxSize: Int) {
        if (running != null || request != null) throw LinkError.busy("The screen is already shared")
        val app = context.applicationContext
        request = Request(connection, id, maxSize.coerceIn(320, 1920))
        val consent = Intent(app, ScreenConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android may refuse to open it from the background; the notification is the way in then.
        showAsk(app, connection.peerName, consent)
        runCatching { app.startActivity(consent) }
    }

    fun stop(context: Context) {
        val waiting = request
        request = null
        waiting?.connection?.replyError(waiting.id, LinkError.denied("Stopped"))
        context.getSystemService(NotificationManager::class.java).cancel(ASK_NOTIFICATION)
        running?.stop(notify = false)
    }

    /** Stops the share if [connection] owns it. */
    fun stopFor(context: Context, connection: LinkConnection) {
        if (request?.connection === connection || running?.connection === connection) stop(context)
    }

    internal fun consentResult(context: Context, granted: Boolean, data: Intent?) {
        context.getSystemService(NotificationManager::class.java).cancel(ASK_NOTIFICATION)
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

    internal fun notification(context: Context, to: String, controlled: Boolean = false): android.app.Notification {
        ensureChannel(context)
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, ScreenMirrorService::class.java).setAction(ScreenMirrorService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(if (controlled) "$to can see and control your screen" else "Showing your screen on $to")
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    /** One running share: projection, encoder and the thread that sends its output. */
    internal class Session(
        private val context: Context,
        val connection: LinkConnection,
        private val projection: MediaProjection,
        private val onEnd: () -> Unit,
    ) {
        private var codec: MediaCodec? = null
        private var display: VirtualDisplay? = null
        @Volatile private var stopped = false
        var stream = 0
            private set
        var width = 0
            private set
        var height = 0
            private set
        /** False while a share of one app (Android 14+) has that app off the screen; control waits for it. */
        @Volatile var contentVisible = true
            private set

        fun begin(maxSize: Int) {
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() = stop(notify = true)

                override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                    contentVisible = isVisible
                }
            }, Handler(Looper.getMainLooper()))
            val metrics = context.resources.displayMetrics
            // The whole screen, bars included, so the mirror fills its frame and taps land where they look.
            val (realW, realH) = PhoneControlService.realSize(context)
            val (w, h) = fit(realW.takeIf { it > 0 } ?: metrics.widthPixels, realH.takeIf { it > 0 } ?: metrics.heightPixels, maxSize)
            width = w
            height = h
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 4).coerceIn(1_000_000, 8_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                // A still screen still sends frames, so a computer that joins late sees it.
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000L)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            encoder.start()
            codec = encoder
            display = projection.createVirtualDisplay(
                "calmos-mirror",
                w,
                h,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null,
            )
            stream = connection.newStreamId()
            connection.openStream(stream)
        }

        /** After the reply that announces [stream], so no chunk arrives before it. */
        fun run() {
            val encoder = codec ?: return
            Thread({ drain(encoder) }, "link-screen").start()
        }

        private fun drain(encoder: MediaCodec) {
            val info = MediaCodec.BufferInfo()
            var waitForKey = false
            val chunk = ByteArray(LinkWire.MAX_CHUNK)
            while (!stopped && !connection.closed) {
                val index = try {
                    encoder.dequeueOutputBuffer(info, 100_000)
                } catch (e: IllegalStateException) {
                    break
                }
                if (index < 0) continue
                val buffer = encoder.getOutputBuffer(index)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (buffer != null && info.size > 0) {
                    // Behind by more than the window: skip until a key frame catches the computer up.
                    if (!config && connection.unacked(stream) > MAX_UNACKED_VIDEO) {
                        if (!waitForKey) requestKeyFrame(encoder)
                        waitForKey = true
                    }
                    if (config || !waitForKey || key) {
                        if (key) waitForKey = false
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
                            if (!connection.sendChunk(stream, chunk, 0, HEADER + take, wait = false)) break
                            left -= take
                            first = false
                        }
                    }
                }
                runCatching { encoder.releaseOutputBuffer(index, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            stop(notify = true)
        }

        private fun requestKeyFrame(encoder: MediaCodec) {
            runCatching { encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        }

        @Synchronized
        fun stop(notify: Boolean) {
            if (stopped) return
            stopped = true
            runCatching { display?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { projection.stop() }
            LinkControl.onMirrorStopped(this)
            if (!connection.closed) {
                connection.endStream(stream, null)
                if (notify) connection.send(JSONObject().put("t", "screen.stop"))
            }
            onEnd()
        }

        companion object {
            private const val HEADER = 8
            private const val MAX_UNACKED_VIDEO = 4L * 1024 * 1024

            /** Fits the screen into [maxSize] on its long side, keeping even sizes for the encoder. */
            fun fit(width: Int, height: Int, maxSize: Int): Pair<Int, Int> {
                val scale = minOf(1f, maxSize.toFloat() / maxOf(width, height))
                fun even(v: Float) = ((v / 2f).roundToInt() * 2).coerceAtLeast(2)
                return even(width * scale) to even(height * scale)
            }
        }
    }
}

/**
 * Asks on the phone, every session. While Control from computers is on, it
 * first asks whether the computer may only see the screen or also control the
 * phone, with show only picked; then Android's own screen capture consent.
 */
class ScreenConsentActivity : Activity() {
    private var asking: AlertDialog? = null
    private var projecting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean(PROJECTING) == true) {
            projecting = true
            return
        }
        val waiting = ScreenMirror.request ?: return finish()
        if (LinkControl.availableFor(this, waiting.connection)) askControl(waiting) else project()
    }

    private fun askControl(waiting: ScreenMirror.Request) {
        val name = LinkControl.askName(waiting.connection.peerName)
        val choices = LinkControl.shareChoices(name)
        var picked = 0
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val theme = if (night) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        asking = AlertDialog.Builder(this, theme)
            .setTitle("Show your screen on $name?")
            .setSingleChoiceItems(choices.toTypedArray(), 0) { _, which -> picked = which }
            .setPositiveButton("Continue") { _, _ ->
                asking = null
                if (ScreenMirror.request !== waiting) {
                    finish()
                } else {
                    waiting.control = LinkControl.grants(available = LinkControl.availableFor(this, waiting.connection), picked = picked == 1)
                    project()
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                asking = null
                decline(waiting)
            }
            .setOnCancelListener {
                asking = null
                decline(waiting)
            }
            .show()
    }

    private fun decline(waiting: ScreenMirror.Request) {
        if (ScreenMirror.request === waiting) ScreenMirror.consentResult(this, false, null)
        finish()
    }

    private fun project() {
        projecting = true
        val manager = getSystemService(MediaProjectionManager::class.java)
        runCatching { startActivityForResult(manager.createScreenCaptureIntent(), 1) }.onFailure {
            ScreenMirror.consentResult(this, false, null)
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(PROJECTING, projecting)
    }

    override fun onDestroy() {
        // Turned or closed while asking: the ask comes back with the activity, or the request waits as before.
        asking?.setOnCancelListener(null)
        asking?.dismiss()
        asking = null
        super.onDestroy()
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
        if (intent?.action == ACTION_STOP) {
            ScreenMirror.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }
        val waiting = ScreenMirror.request
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (waiting == null || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ScreenMirror.request = null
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
            session.begin(waiting.maxSize)
            val controlled = LinkControl.onMirrorStarted(applicationContext, session, picked = waiting.control)
            if (controlled) {
                runCatching {
                    getSystemService(android.app.NotificationManager::class.java)
                        .notify(ScreenMirror.NOTIFICATION, ScreenMirror.notification(this, waiting.connection.peerName, controlled = true))
                }
            }
            waiting.connection.reply(
                waiting.id,
                JSONObject().put("stream", session.stream).put("width", session.width).put("height", session.height).put("codec", "avc")
                    .put("control", controlled),
            )
            // Control is on the phone but not for this share: the computer offers no input.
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
    }
}
