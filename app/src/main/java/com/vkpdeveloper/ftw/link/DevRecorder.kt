package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dev Mode's hand recording: "Record while testing" on a test app's sheet
 * records the phone's screen to a video on the phone while the person tests.
 *
 * The person starts it and answers Android's own capture dialog themselves:
 * CalmOS's accessibility service never presses that dialog for a recording
 * ([ScreenConsentTap] acts only for a computer's mirror, and not while
 * [busy]). Where Android offers it, the dialog lets them record one app only,
 * so notifications and other apps stay out; apps can't pick that choice for
 * them. While it records, an ongoing notification says so, with Stop, beside
 * Android's own capture mark; it stops by itself after 10 minutes.
 *
 * Android records one screen capture at a time, so a recording doesn't start
 * while the screen is shown on a computer, and a computer's share is refused
 * while a recording runs ([ScreenMirror.start]).
 *
 * H.264 at 720p on the long side, 30 frames a second and 4 Mbps, into
 * Movies/CalmOS through MediaStore (Android 10+) or CalmOS's own Movies folder
 * (older), never sent anywhere unless the person taps Share or Send to
 * computer. The video keeps the size it started with: when the phone turns,
 * Android fits the turned screen inside it with bars. The last 20 are kept.
 */
object DevRecorder {
    private const val TAG = "DevRecorder"
    internal const val CHANNEL = "dev_recording"
    internal const val ONGOING = 0x0dea
    private const val SAVED = 0x0deb
    /** The phone has hand recording: listed with Dev Mode's other features while Dev Mode is on. */
    const val FEATURE = "devRecord"

    /**
     * The app a recording's consent dialog is up for, and since when. [id] ties a dialog's answer to the ask
     * that opened it, so a late answer from an older dialog starts nothing. Once approved, the ask holds the
     * screen until the recording service takes it over.
     */
    internal class Ask(val pkg: String, val label: String, val id: Int = askIds.incrementAndGet(), val at: Long = SystemClock.elapsedRealtime())

    private val askIds = AtomicInteger(0)

    /** A dialog unanswered this long no longer holds the screen against a computer's share. */
    private const val ASK_MS = 3 * 60_000L

    @Volatile internal var asking: Ask? = null
    @Volatile internal var running: DevRecording? = null
    /**
     * How many [DevRecordActivity] screens are alive, so Android's capture dialog for a recording may be on screen.
     * Unlike [asking] it never runs out by time: it ends only when that screen goes, so the mirror never presses a
     * recording's dialog.
     */
    private val consentScreens = AtomicInteger(0)

    internal fun consentShowing(): Boolean = consentScreens.get() > 0

    internal fun consentOpened() {
        consentScreens.incrementAndGet()
    }

    internal fun consentClosed() {
        if (consentScreens.decrementAndGet() < 0) consentScreens.set(0)
    }

    private val changes = MutableStateFlow(0)
    /** Goes up when a recording starts, stops or is deleted, for screens that show them. */
    val version: StateFlow<Int> = changes

    internal fun changed() {
        changes.value = changes.value + 1
    }

    /** A recording's dialog is up or one runs: Android's share dialog is the person's to answer, never pressed for them. */
    fun busy(): Boolean = consentShowing() || asking != null || running != null

    /**
     * Whether a recording holds the screen against a computer's share. A dialog left unanswered for [ASK_MS] (its screen
     * gone without a word) is dropped, so it can't keep shares away; its answer, if it still comes, then starts nothing.
     */
    fun holdsScreen(): Boolean {
        val ask = asking
        if (ask != null && SystemClock.elapsedRealtime() - ask.at > ASK_MS) asking = null
        return asking != null || running != null
    }

    fun recording(): Boolean = running != null

    /** The app being recorded now, if any. */
    fun recordingPkg(): String? = running?.pkg

    /** Starts a recording of [pkg] from its sheet; null when the person is now asked, else why not. */
    fun start(context: Context, pkg: String, label: String): String? {
        val app = context.applicationContext
        if (!DevMode.enabled(app)) return DevMode.OFF
        if (pkg !in Prefs(app).devApps) return "Only test apps can be recorded. Add it under Settings > Labs > Dev Mode."
        if (holdsScreen()) return null
        val mirrorBusy = ScreenMirror.running != null || ScreenMirror.request != null
        DevRecordRules.cantStart(mirrorBusy, recording = false, freeBytes = DevRecordings.freeBytes(app))?.let { return it }
        val ask = Ask(pkg, label)
        asking = ask
        val open = Intent(app, DevRecordActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(DevRecordActivity.EXTRA_ASK, ask.id)
        return runCatching { app.startActivity(open) }.fold(
            onSuccess = { null },
            onFailure = {
                asking = null
                "Couldn't ask Android to record"
            },
        )
    }

    /** Stops and saves the recording, if one runs. */
    fun stop(context: Context) {
        running?.stop(null)
    }

    /** Dev Mode went off: a dialog still up starts nothing when it's answered. */
    internal fun dropAsk() {
        if (asking == null) return
        asking = null
        changed()
    }

    /** Why ask [id] can't become a recording now, or null when it still can. Checked again when the service takes it. */
    internal fun cantRecord(context: Context, id: Int): String? {
        // Dev Mode may have gone off (which drops the ask), or the app stopped being a test app, while the dialog was up.
        if (!DevMode.enabled(context)) return "Not recording: Dev Mode is off"
        val ask = asking?.takeIf { it.id == id } ?: return "Not recording: the request was withdrawn"
        noLongerAllowed(context, ask.pkg, ask.label)?.let { return it }
        // A computer's share may have started while the dialog was up; it keeps the screen.
        if (ScreenMirror.running != null || ScreenMirror.request != null) return DevRecordRules.MIRROR_BUSY
        return null
    }

    /** Why a recording of [pkg] may no longer start: Dev Mode went off, or it stopped being a test app. */
    internal fun noLongerAllowed(context: Context, pkg: String, label: String): String? {
        if (!DevMode.enabled(context)) return "Not recording: Dev Mode is off"
        if (pkg !in Prefs(context).devApps) return "Not recording: $label is no longer a test app"
        return null
    }

    /** The recording service took ask [id] over (or gave it up); false when it was dropped meanwhile. */
    internal fun release(id: Int): Boolean {
        if (asking?.id != id) return false
        asking = null
        return true
    }

    /** Android's capture dialog for ask [id] was answered (or closed). The person tapped it; CalmOS never does. */
    internal fun consentResult(activity: Activity, id: Int, granted: Boolean, data: Intent?) {
        // An answer from an older dialog, whose ask ran out or was replaced, starts nothing.
        val ask = asking?.takeIf { it.id == id } ?: return
        if (!granted || data == null) {
            release(id)
            return changed()
        }
        cantRecord(activity, id)?.let {
            release(id)
            Toast.makeText(activity, it, Toast.LENGTH_LONG).show()
            return changed()
        }
        // Approved: the ask keeps holding the screen, with a fresh clock, until the service takes it over.
        asking = Ask(ask.pkg, ask.label, ask.id)
        val intent = Intent(activity, DevRecordService::class.java)
            .putExtra(DevRecordService.EXTRA_DATA, data)
            .putExtra(DevRecordService.EXTRA_PKG, ask.pkg)
            .putExtra(DevRecordService.EXTRA_LABEL, ask.label)
            .putExtra(DevRecordService.EXTRA_ASK, ask.id)
        // The dialog's screen is in front, so the foreground service may start, and the test app may open.
        runCatching { ContextCompat.startForegroundService(activity, intent) }.onFailure {
            Log.w(TAG, "Could not start recording", it)
            release(id)
            Toast.makeText(activity, "Couldn't start recording", Toast.LENGTH_LONG).show()
            return changed()
        }
        activity.packageManager.getLaunchIntentForPackage(ask.pkg)?.let { open ->
            runCatching { activity.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        changed()
    }

    /**
     * Android's capture dialog. Android 14 and later offer recording one app or the entire
     * screen; the choice is left to the person, as is the start button.
     */
    internal fun captureIntent(manager: MediaProjectionManager): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
        } else {
            manager.createScreenCaptureIntent()
        }

    internal fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            // Low, so no heads-up covers the app being recorded; the status bar still shows it.
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Test recordings", NotificationManager.IMPORTANCE_LOW))
        }
    }

    /** The notification for as long as it records: what, since when, and Stop. */
    internal fun ongoing(context: Context, label: String, startedAt: Long): android.app.Notification {
        ensureChannel(context)
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, DevRecordService::class.java).setAction(DevRecordService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_hi_camera)
            .setContentTitle("Recording $label")
            .setContentText("Your screen is being recorded. Stops by itself after ${DevRecordRules.MAX_MS / 60_000} minutes.")
            .setWhen(startedAt)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    /** After it stopped: where it went, with Share, Send to computer (when one is paired) and Delete. */
    internal fun saved(context: Context, saved: DevRecordings.Saved, title: String, paired: Boolean) {
        ensureChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val uri = saved.uri
        val code = uri.toString().hashCode()
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DevRecordings.MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val send = Intent(Intent.ACTION_SEND).setType(DevRecordings.MIME).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri(saved.name, uri) }
        val share = Intent.createChooser(send, "Share recording").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val delete = Intent(context, DevRecordReceiver::class.java).setAction(DevRecordReceiver.ACTION_DELETE)
            .putExtra(DevRecordReceiver.EXTRA_URI, uri.toString())
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_hi_camera)
            .setContentTitle(title)
            .setContentText(saved.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(saved.text))
            .setContentIntent(PendingIntent.getActivity(context, code, view, flags))
            .setAutoCancel(true)
            .addAction(0, "Share", PendingIntent.getActivity(context, code + 1, share, flags))
        if (paired) {
            // CalmOS's own "Send to computer", as from Android's share sheet: the file goes to the connected computer.
            val toComputer = Intent(context, SendToComputerActivity::class.java).setAction(Intent.ACTION_SEND)
                .setType(DevRecordings.MIME).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            builder.addAction(0, "Send to computer", PendingIntent.getActivity(context, code + 2, toComputer, flags))
        }
        builder.addAction(0, "Delete", PendingIntent.getBroadcast(context, code + 3, delete, flags))
        runCatching { nm.notify(SAVED, builder.build()) }
    }

    /** Nothing could be kept: say why. */
    internal fun failed(context: Context, title: String, text: String) {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_hi_camera)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(SAVED, notification) }
    }

    internal fun cancelSaved(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(SAVED) }
    }

    /** Reads pairings from disk the first time: off the main thread. */
    internal fun computerPaired(context: Context): Boolean {
        LinkPeers.ensureLoaded(context)
        return Prefs(context).companionEnabled && LinkPeers.peers.value.isNotEmpty()
    }
}

/**
 * One recording, from the projection to the saved file. The encoder's output is
 * written on a thread of its own; stopping signals the end of input there, so
 * the file always gets its last frames and a proper ending.
 */
internal class DevRecording(
    private val context: Context,
    private val projection: MediaProjection,
    val pkg: String,
    val label: String,
    private val onEnd: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    val startedAt = System.currentTimeMillis()
    private val startedClock = SystemClock.elapsedRealtime()
    private var codec: MediaCodec? = null
    private var input: Surface? = null
    private var display: VirtualDisplay? = null
    private var muxer: MediaMuxer? = null
    private var out: DevRecordings.Target? = null
    private var track = -1
    private var samples = 0
    @Volatile private var stopping = false
    /** Why it stopped, when not by the person: the notification's title. */
    @Volatile private var reason: String? = null
    private var thread: Thread? = null

    private val cap = Runnable { stop(null) }
    private val watchSpace = object : Runnable {
        override fun run() {
            if (stopping) return
            val free = DevRecordings.freeBytes(context)
            if (free in 0 until DevRecordRules.STOP_FREE_BYTES) return stop(DevRecordRules.STORAGE_FULL)
            main.postDelayed(this, SPACE_CHECK_MS)
        }
    }

    /** Holds the lock, so a Stop from another thread waits until what it opened is known. Does nothing once stopped. */
    @Synchronized fun begin() {
        if (stopping) return
        // Android 14+: the callback before the virtual display.
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stop(DevRecordRules.ANDROID_STOPPED)
        }, main)
        val (realW, realH) = PhoneControlService.realSize(context)
        val metrics = context.resources.displayMetrics
        val (w, h) = DevRecordRules.size(realW.takeIf { it > 0 } ?: metrics.widthPixels, realH.takeIf { it > 0 } ?: metrics.heightPixels)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, DevRecordRules.BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, DevRecordRules.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, DevRecordRules.KEY_FRAME_SECONDS)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, DevRecordRules.REPEAT_US)
        }
        codec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // KEY_FRAME_RATE is only a hint: without this cap a 120 Hz screen in motion is encoded at 120 frames a second.
            val capped = MediaFormat(format).apply { setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, DevRecordRules.FPS.toFloat()) }
            try {
                open(capped)
            } catch (e: Exception) {
                Log.w(TAG, "The encoder refused the frame rate cap; recording without it", e)
                open(format)
            }
        } else {
            open(format)
        }
        val target = DevRecordings.create(context, DevRecordRules.fileName(label, startedAt))
        out = target
        muxer = target.muxer()
        // The screen as it is now; a turned phone is fitted inside this size with bars.
        display = projection.createVirtualDisplay("calmos-recording", w, h, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null)
        thread = Thread({ drain() }, "calmos-recording").also { it.start() }
        main.postDelayed(cap, DevRecordRules.MAX_MS)
        main.postDelayed(watchSpace, SPACE_CHECK_MS)
    }

    /** A started encoder with [format], its surface in [input]; releases both if that fails. */
    private fun open(format: MediaFormat): MediaCodec {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            input = encoder.createInputSurface()
            encoder.start()
            return encoder
        } catch (e: Exception) {
            runCatching { encoder.release() }
            runCatching { input?.release() }
            input = null
            throw e
        }
    }

    /** Stops and saves; [why] is the title when it wasn't the person's Stop. From any thread. */
    fun stop(why: String?) {
        // Same lock as begin(): stopped before it, begin opens nothing; after it, the writer thread finishes.
        val noWriter = synchronized(this) {
            if (stopping) return
            if (why != null) reason = why
            stopping = true
            thread == null
        }
        main.removeCallbacks(cap)
        main.removeCallbacks(watchSpace)
        // The encoder's end of input, so the writer thread finishes the file.
        runCatching { codec?.signalEndOfInputStream() }
        if (noWriter) finish()
    }

    private fun drain() {
        val encoder = codec ?: return finish()
        val info = MediaCodec.BufferInfo()
        var endAsked = 0L
        try {
            while (true) {
                if (stopping && endAsked == 0L) endAsked = SystemClock.elapsedRealtime()
                // A stop whose end never arrives (some encoders) still finishes.
                if (endAsked != 0L && SystemClock.elapsedRealtime() - endAsked > END_WAIT_MS) break
                val index = encoder.dequeueOutputBuffer(info, DEQUEUE_US)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val mux = muxer ?: break
                        if (track < 0) {
                            track = mux.addTrack(encoder.outputFormat)
                            mux.start()
                        }
                    }
                    index >= 0 -> {
                        val buffer = encoder.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && !config && info.size > 0 && track >= 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer?.writeSampleData(track, buffer, info)
                            samples++
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Recording stopped", e)
            if (reason == null) {
                val free = DevRecordings.freeBytes(context)
                reason = if (free in 0 until DevRecordRules.MIN_FREE_BYTES) DevRecordRules.STORAGE_FULL else "The recording stopped"
            }
        }
        finish()
    }

    /** Releases everything and keeps the file, or drops it when nothing was written. Once. */
    @Synchronized private fun finish() {
        if (done) return
        done = true
        val seconds = SystemClock.elapsedRealtime() - startedClock
        runCatching { display?.release() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { input?.release() }
        val written = samples > 0 && runCatching { muxer?.stop() }.isSuccess
        runCatching { muxer?.release() }
        runCatching { projection.stop() }
        val target = out
        val saved = if (target != null && written) target.keep(seconds, label) else null
        if (target != null && saved == null) target.discard()
        // Pruning (a MediaStore query and deletes) and the pairings lookup stay off the main thread; only the
        // notification goes there. finish() runs on the writer thread, or on the caller's when there was none.
        val after = Runnable {
            if (saved != null) runCatching { DevRecordings.prune(context) }.onFailure { Log.w(TAG, "Could not prune recordings", it) }
            val paired = saved != null && runCatching { DevRecorder.computerPaired(context) }.getOrDefault(false)
            main.post {
                when {
                    saved != null -> DevRecorder.saved(context, saved, reason ?: "Recording saved", paired)
                    else -> DevRecorder.failed(context, reason ?: "Nothing was recorded", "No video was kept.")
                }
                onEnd()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) Thread(after, "calmos-recording-end").start() else after.run()
    }

    @Volatile private var done = false

    private companion object {
        const val TAG = "DevRecorder"
        /** A frame or the end of input ends the wait at once, so this only sets how often a still screen wakes the writer. */
        const val DEQUEUE_US = 100_000L
        const val END_WAIT_MS = 3_000L
        const val SPACE_CHECK_MS = 5_000L
    }
}

/** Where recordings go, and the list Settings > Labs > Dev Mode > Recordings shows. */
object DevRecordings {
    internal const val MIME = "video/mp4"

    /** One saved recording. */
    class Saved(val uri: Uri, val name: String, val bytes: Long, val text: String)

    /** One recording in the list. */
    class Entry(val uri: Uri, val name: String, val bytes: Long, val modifiedMs: Long, internal val file: File?)

    /** The file a recording is written to, until it's kept or discarded. */
    internal class Target(private val context: Context, val uri: Uri, val name: String, private val pfd: ParcelFileDescriptor?, private val file: File?) {
        fun muxer(): MediaMuxer =
            if (pfd != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            else MediaMuxer(requireNotNull(file).path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        fun keep(ms: Long, label: String): Saved? {
            val size = pfd?.let { runCatching { it.statSize }.getOrDefault(-1L) } ?: file?.length() ?: -1L
            runCatching { pfd?.close() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && file == null) {
                val ok = runCatching {
                    context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                }.isSuccess
                if (!ok) return null
            }
            return Saved(uri, name, size, DevRecordRules.savedText(label, ms, size.coerceAtLeast(0)))
        }

        fun discard() {
            runCatching { pfd?.close() }
            if (file != null) file.delete() else runCatching { context.contentResolver.delete(uri, null, null) }
        }
    }

    /** API 29+: MediaStore Movies/CalmOS, no permission needed. Older: CalmOS's own Movies folder. */
    internal fun create(context: Context, name: String): Target {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME)
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection(), values) ?: error("No space")
            val pfd = try {
                context.contentResolver.openFileDescriptor(uri, "rw") ?: error("Could not write")
            } catch (e: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw e
            }
            return Target(context, uri, name, pfd, null)
        }
        // A new file each time: a clock set back can give the same name as an earlier recording.
        val dir = oldDir(context)
        var file = File(dir, name)
        var n = 2
        while (!file.createNewFile()) {
            if (n > 99) error("Could not write")
            file = File(dir, "${name.removeSuffix(".mp4")}-${n++}.mp4")
        }
        return Target(context, FileProvider.getUriForFile(context, "${context.packageName}.files", file), file.name, null, file)
    }

    /** Newest first. Off the main thread. */
    fun list(context: Context): List<Entry> {
        val entries = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val out = mutableListOf<Entry>()
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
            // Only CalmOS's own videos come back without a media permission, and only the finished ones are listed.
            runCatching {
                context.contentResolver.query(
                    collection(),
                    columns,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
                    arrayOf(RELATIVE_DIR),
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        out += Entry(ContentUris.withAppendedId(collection(), id), c.getString(1) ?: "Recording", c.getLong(2), c.getLong(3) * 1000, null)
                    }
                }
            }
            out
        } else {
            // Never lets Settings crash: a file the provider can't name is left out.
            runCatching { oldDir(context).listFiles { f -> f.isFile && f.name.endsWith(".mp4") } }.getOrNull().orEmpty().mapNotNull { f ->
                runCatching { Entry(FileProvider.getUriForFile(context, "${context.packageName}.files", f), f.name, f.length(), f.lastModified(), f) }.getOrNull()
            }
        }
        val byId = entries.associateBy { it.uri.toString() }
        return DevRecordRules.newestFirst(entries.map { DevRecordRules.Item(it.uri.toString(), it.name, it.bytes, it.modifiedMs) }).mapNotNull { byId[it.id] }
    }

    /** Deletes one of CalmOS's recordings; false when Android didn't let it. */
    fun delete(context: Context, uri: Uri): Boolean {
        val ok = if (uri.authority == MediaStore.AUTHORITY) {
            runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
        } else {
            list(context).firstOrNull { it.uri == uri }?.file?.delete() == true
        }
        DevRecorder.changed()
        return ok
    }

    /** Keeps the last [DevRecordRules.KEEP]. */
    internal fun prune(context: Context) {
        val all = list(context)
        val gone = DevRecordRules.toDelete(all.map { DevRecordRules.Item(it.uri.toString(), it.name, it.bytes, it.modifiedMs) }).map { it.id }.toSet()
        all.filter { it.uri.toString() in gone }.forEach { delete(context, it.uri) }
        DevRecorder.changed()
    }

    /** Free space where recordings go, or -1 when it can't be read. */
    internal fun freeBytes(context: Context): Long = runCatching {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        StatFs(dir.path).availableBytes
    }.getOrDefault(-1L)

    private val RELATIVE = "${Environment.DIRECTORY_MOVIES}/${DevRecordRules.FOLDER}"
    /** MediaStore's RELATIVE_PATH for a recording, as it reads back (with the trailing slash). */
    internal val RELATIVE_DIR = "$RELATIVE/"

    private fun collection(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    private fun oldDir(context: Context): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(context.filesDir, "Movies"), DevRecordRules.FOLDER).apply { mkdirs() }
}

/**
 * Shows Android's capture dialog for a hand recording and hands its answer to
 * [DevRecorder]. The person taps it: [ScreenConsentTap] leaves it alone while
 * this screen is alive ([DevRecorder.consentShowing]), however long it is up.
 */
class DevRecordActivity : Activity() {
    private var answered = false
    /** This screen counts toward [DevRecorder.consentShowing]. */
    private var counted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean(ASKED) == true) {
            // Recreated (the phone turned) with the dialog still up: its answer comes back here.
            countConsent()
            return
        }
        if (DevRecorder.asking?.id != askId) return finish()
        countConsent()
        val manager = getSystemService(MediaProjectionManager::class.java)
        runCatching { startActivityForResult(DevRecorder.captureIntent(manager), 1) }.onFailure {
            answer(false, null)
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ASKED, true)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        answer(resultCode == RESULT_OK, data)
        finish()
    }

    override fun onDestroy() {
        // Closed without an answer: the dialog is no longer up.
        if (isFinishing && !answered) answer(false, null)
        // A recreated screen counts itself again, in the same step as this one goes.
        if (counted) {
            counted = false
            DevRecorder.consentClosed()
        }
        super.onDestroy()
    }

    private fun countConsent() {
        if (counted) return
        counted = true
        DevRecorder.consentOpened()
    }

    private fun answer(granted: Boolean, data: Intent?) {
        if (answered) return
        answered = true
        DevRecorder.consentResult(this, askId, granted, data)
    }

    /** The ask that opened this screen; a recreated screen keeps its intent. */
    private val askId: Int get() = intent?.getIntExtra(EXTRA_ASK, 0) ?: 0

    companion object {
        internal const val EXTRA_ASK = "ask"
        private const val ASKED = "asked"
    }
}

/** Holds the mediaProjection foreground service Android requires while a recording runs. */
class DevRecordService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val running = DevRecorder.running
            if (running == null) stopSelf() else running.stop(null)
            return START_NOT_STICKY
        }
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val pkg = intent?.getStringExtra(EXTRA_PKG).orEmpty()
        val label = intent?.getStringExtra(EXTRA_LABEL).orEmpty().ifEmpty { pkg }
        val ask = intent?.getIntExtra(EXTRA_ASK, 0) ?: 0
        if (data == null || pkg.isEmpty() || DevRecorder.running != null) {
            DevRecorder.release(ask)
            DevRecorder.changed()
            if (DevRecorder.running == null) stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        var projection: MediaProjection? = null
        try {
            // Android 14+: foreground first, then the projection.
            ServiceCompat.startForeground(this, DevRecorder.ONGOING, DevRecorder.ongoing(this, label, System.currentTimeMillis()), type)
            // Dev Mode, the test app and a computer's share are checked again as the service takes the ask over.
            DevRecorder.cantRecord(this, ask)?.let { why ->
                DevRecorder.release(ask)
                DevRecorder.changed()
                DevRecorder.failed(this, why, "No video was kept.")
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data) ?: error("No projection")
            val recording = DevRecording(applicationContext, projection, pkg, label) {
                DevRecorder.running = null
                DevRecorder.changed()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            DevRecorder.running = recording
            // The ask was dropped (Dev Mode went off) after the check above: nothing is recorded.
            if (!DevRecorder.release(ask)) error("The request was withdrawn")
            // Taken over. A settings refresh may have removed the test app (or Dev Mode gone off) since the check
            // above, which nothing drops the ask for, so both are checked again before anything is recorded. The
            // ask is taken only now so the screen stays held from the dialog to the recording.
            DevRecorder.noLongerAllowed(this, pkg, label)?.let { why ->
                // Stopped before begin(): it opens nothing, stops the projection and says no video was kept.
                recording.stop(why)
                return START_NOT_STICKY
            }
            DevRecorder.cancelSaved(this)
            recording.begin()
            DevRecorder.changed()
        } catch (e: Exception) {
            Log.w("DevRecorder", "Could not start recording", e)
            DevRecorder.release(ask)
            val failed = DevRecorder.running
            if (failed != null) {
                // Its end releases what it opened and says nothing was kept.
                failed.stop("Couldn't start recording")
            } else {
                runCatching { projection?.stop() }
                DevRecorder.failed(this, "Couldn't start recording", "Android didn't let CalmOS record the screen.")
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        DevRecorder.running?.stop(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DATA = "data"
        const val EXTRA_PKG = "pkg"
        const val EXTRA_LABEL = "label"
        const val EXTRA_ASK = "ask"
        const val ACTION_STOP = "stop"
    }
}

/** The saved notification's Delete. */
class DevRecordReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DELETE) return
        val uri = intent.getStringExtra(EXTRA_URI)?.let(Uri::parse) ?: return
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                val ok = DevRecordings.delete(app, uri)
                Handler(Looper.getMainLooper()).post {
                    DevRecorder.cancelSaved(app)
                    Toast.makeText(app, if (ok) "Recording deleted" else "Couldn't delete the recording", Toast.LENGTH_SHORT).show()
                }
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_DELETE = "com.vkpdeveloper.ftw.link.DEV_RECORDING_DELETE"
        const val EXTRA_URI = "uri"
    }
}
