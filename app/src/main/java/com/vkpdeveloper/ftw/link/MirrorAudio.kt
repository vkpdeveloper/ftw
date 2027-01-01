package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.R
import org.json.JSONObject
import java.nio.ByteBuffer

/**
 * `mirror.audio`: while the screen is shared, the phone's sound plays on the
 * computer too (Android 10+). It is captured from the same MediaProjection
 * the screen share holds, so it needs no consent of its own beyond
 * RECORD_AUDIO, which Android asks for any playback capture. Only what apps
 * play for media, games and unknown uses is captured; apps that opt out of
 * capture, and calls, stay silent. The phone's own speaker keeps playing,
 * unless the computer asks with `mutePhone` ([PhoneMute]).
 *
 * The computer turns it on and off with `screen.audio.set`; every change is
 * told with a `screen.audio` event, which names the stream when sound flows.
 * The stream is AAC-LC, 48 kHz stereo, framed like the screen's video: an
 * 8-byte header (flags, then 7 bytes of presentation time in microseconds,
 * on the same clock as the video) and one AAC frame per chunk. The first
 * chunk carries the AudioSpecificConfig with flag 0x02.
 *
 * Silence is not sent: once nothing has played for [SoundGate.HOLD_MS]
 * (nothing playing, or the share paused or the phone's screen off with
 * nothing playing), frames stop going out, and the first sound sends again.
 * The encoder keeps running, so times stay on the same clock and jump
 * across the gap; the computer starts playing a little ahead again after it.
 * While the picture is quiet too and no app plays anything, the capture itself
 * stops ([parks]), since a running recorder can keep the phone from sleeping.
 *
 * Playback capture goes through Android's remote submix, which Android
 * counts as recording output and not the microphone, so the share's
 * mediaProjection foreground service covers it with no microphone type.
 */
object MirrorAudio {
    const val FEATURE = "mirror.audio"

    /** `screen.audio` reasons: why there is no sound. */
    const val REASON_PERMISSION = "permission"
    const val REASON_UNSUPPORTED = "unsupported"
    const val REASON_FAILED = "failed"

    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 2
    const val BITRATE = 128_000
    /** PCM frames in one AAC-LC frame. */
    const val FRAME_SAMPLES = 1024
    const val HEADER = 8
    const val FLAG_CONFIG = 0x02

    /**
     * Sound waiting for the computer's ack past this, about a second and a
     * half, is dropped rather than heard late. The computer acks every 4 KB.
     */
    const val MAX_UNACKED = 24L * 1024

    /** Silence this long, with nobody watching and nothing playing, stops the capture until something plays. */
    internal const val PARK_AFTER_MS = 10_000L

    private const val ASK_NOTIFICATION = 0x11_55
    private const val PREFS = "mirror_audio"
    private const val ASKED = "asked"
    private const val TAG = "MirrorAudio"

    /** The share whose computer wants sound; null while none does. */
    @Volatile private var wanted: ScreenMirror.Session? = null
    /** That computer's `mutePhone`, and whether it sent one at all. */
    @Volatile private var mutePhone = false
    @Volatile private var muteAsked = false
    @Volatile private var capture: Capture? = null

    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.Q

    fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** What `screen.audio` says, and the `screen.audio.set` reply. */
    fun state(on: Boolean, reason: String? = null, stream: Int? = null): JSONObject {
        val state = JSONObject().put("on", on)
        if (reason != null) state.put("reason", reason)
        if (stream != null) {
            state.put("stream", stream).put("codec", "aac").put("rate", SAMPLE_RATE).put("channels", CHANNELS)
        }
        return state
    }

    /** One stream chunk: [flags], [ptsUs] in 7 bytes big-endian, then [length] bytes of [data] from its position. */
    fun frame(flags: Int, ptsUs: Long, data: ByteBuffer, length: Int): ByteArray {
        val chunk = ByteArray(HEADER + length)
        chunk[0] = flags.toByte()
        for (i in 1..7) chunk[i] = (ptsUs ushr ((7 - i) * 8)).toByte()
        data.get(chunk, HEADER, length)
        return chunk
    }

    /** `screen.audio.set`: the computer that shows the screen turns its sound on or off. */
    fun set(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        val session = ScreenMirror.running?.takeIf { it.connection === connection }
            ?: throw LinkError.denied("Show the phone's screen on this computer first")
        val app = context.applicationContext
        return if (m.optBoolean("on", true)) start(app, session, m.has("mutePhone"), m.optBoolean("mutePhone", false)) else stop(app, session)
    }

    @Synchronized
    private fun start(context: Context, session: ScreenMirror.Session, asked: Boolean, mute: Boolean): JSONObject {
        wanted = session
        muteAsked = asked
        mutePhone = asked && mute
        capture?.takeIf { it.session === session && !it.stopped }?.let {
            // Sound already plays: only the mute may change.
            PhoneMute.want(context, it, mutePhone, muteTeller(session))
            return state(true, stream = it.stream)
        }
        if (supported() && granted(context)) return begin(context, session)
        val state = if (!supported()) {
            state(false, REASON_UNSUPPORTED)
        } else {
            showAsk(context, session.connection.peerName)
            state(false, REASON_PERMISSION)
        }
        tell(session, state)
        return state
    }

    @Synchronized
    private fun stop(context: Context, session: ScreenMirror.Session): JSONObject {
        if (wanted === session) wanted = null
        val running = capture?.takeIf { it.session === session }
        capture = null
        running?.let { PhoneMute.end(context, it) }
        running?.stop()
        val state = state(false)
        tell(session, state)
        return state
    }

    /** Starts capturing for [session] and tells its computer how that went. */
    private fun begin(context: Context, session: ScreenMirror.Session): JSONObject {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return state(false, REASON_UNSUPPORTED).also { tell(session, it) }
        cancelAsk(context)
        val started = try {
            Capture.open(context, session) { failed -> ended(failed) }
        } catch (e: Exception) {
            Log.w(TAG, "Could not capture the phone's sound", e)
            return state(false, REASON_FAILED).also { tell(session, it) }
        }
        capture = started
        val state = state(true, stream = started.stream)
        // Announced before the first chunk, so the computer takes the stream first.
        tell(session, state)
        PhoneMute.begin(context, started, mutePhone, muteTeller(session))
        started.run()
        return state
    }

    /** The capture stopped on its own: the projection ended, or reading or encoding failed. */
    @Synchronized
    private fun ended(failed: Capture) {
        if (capture !== failed) return
        capture = null
        if (wanted === failed.session) tell(failed.session, state(false, REASON_FAILED))
    }

    private fun tell(session: ScreenMirror.Session, state: JSONObject) {
        val connection = session.connection
        if (connection.closed || ScreenMirror.running !== session) return
        connection.send(JSONObject(state.toString()).put("t", "screen.audio"))
    }

    /** `screen.audio.mute` to [session]'s computer, only when it asked with `mutePhone`. */
    private fun muteTeller(session: ScreenMirror.Session): ((String) -> Unit)? {
        if (!muteAsked) return null
        return { mute ->
            val connection = session.connection
            if (!connection.closed && ScreenMirror.running === session) {
                connection.send(JSONObject().put("t", PhoneMute.EVENT).put("mute", mute))
            }
        }
    }

    /** The share ends: its sound goes with it, and the screen's own stop tells the computer. */
    @Synchronized
    internal fun onMirrorStopped(context: Context, session: ScreenMirror.Session) {
        if (wanted === session) wanted = null
        val running = capture?.takeIf { it.session === session } ?: return
        capture = null
        PhoneMute.end(context, running)
        running.stop()
        context.getSystemService(NotificationManager::class.java)?.cancel(ASK_NOTIFICATION)
    }

    /** [session]'s picture paused or went on ([ScreenMirror.Session.pictureQuiet]). Any thread. */
    internal fun onMirrorPaused(session: ScreenMirror.Session) {
        capture?.takeIf { it.session === session }?.wake()
    }

    /**
     * Whether the capture stops for now: the picture is quiet, no app is [playing] what it hears, and
     * nothing was sent for [shutMs]. Never while the picture is live, as starting again clips the
     * first moment of a sound.
     */
    internal fun parks(pictureQuiet: Boolean, playing: Boolean, shutMs: Long): Boolean =
        pictureQuiet && !playing && shutMs >= PARK_AFTER_MS

    /** The answer from Android's permission dialog: sound starts for the share that wants it. */
    @Synchronized
    fun permissionAnswered(context: Context, granted: Boolean) {
        val session = wanted ?: return
        if (!granted || ScreenMirror.running !== session) return
        if (capture?.session === session) return
        begin(context.applicationContext, session)
    }

    /** Whether Android will show its dialog: never asked yet, or asked and not refused for good. */
    internal fun dialogWillShow(askedBefore: Boolean, rationale: Boolean): Boolean = !askedBefore || rationale

    private fun showAsk(context: Context, to: String) {
        ScreenMirror.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MirrorAudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, ScreenMirror.CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Play this phone's sound on ${ScreenMirror.shareName(to)}?")
            .setContentText("Tap to allow. Only sound from apps is shared, not the microphone.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ASK_NOTIFICATION, notification) }
    }

    internal fun cancelAsk(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ASK_NOTIFICATION)
    }

    internal fun askedBefore(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)

    internal fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(ASKED, true) }
    }

    internal fun appSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The phone's sound for one share: playback capture, an AAC encoder and the thread that sends its frames. */
    private class Capture(
        private val context: Context,
        val session: ScreenMirror.Session,
        private val record: AudioRecord,
        private val codec: MediaCodec,
        private val onEnd: (Capture) -> Unit,
    ) {
        val connection: LinkConnection = session.connection
        val stream: Int = connection.newStreamId()
        @Volatile var stopped = false
            private set
        private val lock = Object()
        /** An app plays something the capture can hear. Written under [lock]. */
        @Volatile private var playing = true

        @RequiresApi(Build.VERSION_CODES.Q)
        fun run() {
            connection.openStream(stream)
            Thread({ loop() }, "link-screen-audio").start()
        }

        @RequiresApi(Build.VERSION_CODES.Q)
        private fun loop() {
            val info = MediaCodec.BufferInfo()
            val clock = AudioClock(SAMPLE_RATE)
            val gate = SoundGate()
            val block = FRAME_SAMPLES * CHANNELS * 2
            val audio = context.getSystemService(AudioManager::class.java)
            val players = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                    synchronized(lock) {
                        playing = heard(configs)
                        lock.notifyAll()
                    }
                }
            }
            var lastOpen = SystemClock.elapsedRealtime()
            var failed = false
            try {
                audio.registerAudioPlaybackCallback(players, Handler(Looper.getMainLooper()))
                // Read under the lock, so it never overwrites a newer answer from the callback.
                synchronized(lock) { playing = heard(audio.activePlaybackConfigurations) }
                while (!stopped && !connection.closed) {
                    val input = codec.dequeueInputBuffer(DEQUEUE_US)
                    if (input >= 0) {
                        val buffer = codec.getInputBuffer(input) ?: error("No input buffer")
                        buffer.clear()
                        val read = record.read(buffer, minOf(block, buffer.capacity()))
                        if (read < 0) {
                            if (!stopped) failed = true
                            break
                        }
                        val pts = clock.next(System.nanoTime() / 1000, read / (CHANNELS * 2))
                        // Measured in place, before the encoder takes the buffer back.
                        val now = SystemClock.elapsedRealtime()
                        val peak = if (read > 0) MuteCheck.peak(buffer, read) else -1
                        gate.heard(now, peak)
                        PhoneMute.listening(this)?.let { level ->
                            PhoneMute.step(context, this, now, if (level) peak else -1)
                        }
                        codec.queueInputBuffer(input, 0, read, pts, 0)
                    }
                    val turn = SystemClock.elapsedRealtime()
                    val open = gate.open(turn)
                    if (open) lastOpen = turn
                    drain(info, open)
                    if (parks(session.pictureQuiet, playing, turn - lastOpen)) {
                        park()
                        lastOpen = SystemClock.elapsedRealtime()
                    }
                }
            } catch (e: Exception) {
                if (!stopped) {
                    Log.w(TAG, "The phone's sound stopped", e)
                    failed = true
                }
            } finally {
                runCatching { audio.unregisterAudioPlaybackCallback(players) }
            }
            stopped = true
            // However it ended (stopped, failed, the connection closed), the phone's volume comes back.
            PhoneMute.end(context, this)
            release()
            if (failed) onEnd(this)
        }

        /** Whether any of the players in [configs] plays what the capture takes. */
        @RequiresApi(Build.VERSION_CODES.Q)
        private fun heard(configs: List<AudioPlaybackConfiguration>): Boolean =
            configs.any { it.audioAttributes.usage in USAGES }

        /**
         * Stops the recorder and sleeps until an app plays, the picture goes on or the capture ends.
         * The encoder stays open, and [AudioClock] jumps the gap.
         */
        private fun park() {
            record.stop()
            synchronized(lock) {
                while (!stopped && !connection.closed && session.pictureQuiet && !playing) lock.wait(PARKED_WAIT_MS)
            }
            if (stopped || connection.closed) return
            // A [stop] that lands just before this start has set [stopped], so the loop ends before it reads.
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Capture did not start again" }
        }

        /** Something [park] waits on changed. */
        fun wake() {
            synchronized(lock) { lock.notifyAll() }
        }

        /** [sound]: something played lately ([SoundGate]); otherwise only the config goes. */
        private fun drain(info: MediaCodec.BufferInfo, sound: Boolean) {
            while (true) {
                val index = codec.dequeueOutputBuffer(info, 0)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (index < 0) return
                val buffer = codec.getOutputBuffer(index)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                // Behind: frames drop instead of playing late; the config never drops.
                if (buffer != null && info.size > 0 && info.size <= LinkWire.MAX_CHUNK - HEADER &&
                    (config || (sound && connection.unacked(stream) <= MAX_UNACKED))
                ) {
                    buffer.position(info.offset)
                    val chunk = frame(if (config) FLAG_CONFIG else 0, info.presentationTimeUs, buffer, info.size)
                    connection.sendChunk(stream, chunk, 0, chunk.size, wait = false)
                }
                codec.releaseOutputBuffer(index, false)
            }
        }

        /** Ends the capture; the thread lets go of the recorder and the encoder as it leaves. */
        fun stop() {
            if (stopped) return
            stopped = true
            wake()
            // Unblocks a read waiting on the thread.
            runCatching { record.stop() }
        }

        /** On the thread, once it is done with both. */
        private fun release() {
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (!connection.closed) connection.endStream(stream, null)
        }

        companion object {
            private const val DEQUEUE_US = 10_000L
            /** A parked capture is woken when anything changes; this only bounds a wake that was missed. */
            private const val PARKED_WAIT_MS = 5_000L
            /** What is captured, and so what wakes a parked capture. */
            private val USAGES = intArrayOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)

            @RequiresApi(Build.VERSION_CODES.Q)
            @SuppressLint("MissingPermission")
            fun open(context: Context, session: ScreenMirror.Session, onEnd: (Capture) -> Unit): Capture {
                check(granted(context)) { "No audio permission" }
                val config = AudioPlaybackCaptureConfiguration.Builder(session.projection)
                    .apply { USAGES.forEach { addMatchingUsage(it) } }
                    .build()
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
                val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                val record = AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(min, FRAME_SAMPLES * CHANNELS * 2) * 4)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
                var codec: MediaCodec? = null
                try {
                    check(record.state == AudioRecord.STATE_INITIALIZED) { "Capture did not start" }
                    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                    codec = encoder
                    val audio = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_SAMPLES * CHANNELS * 2 * 4)
                    }
                    encoder.configure(audio, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    encoder.start()
                    record.startRecording()
                    check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Capture did not start" }
                    return Capture(context.applicationContext, session, record, encoder, onEnd)
                } catch (e: Exception) {
                    runCatching { record.release() }
                    runCatching { codec?.release() }
                    throw e
                }
            }
        }
    }
}

/**
 * Whether captured sound goes to the computer: while it plays and for
 * [holdMs] after the last sound, so a pause between words or tracks plays as
 * usual, but silence (nothing playing, also while the share is paused or the
 * phone's screen is off) sends nothing, about 47 frames a second saved. The
 * first read with sound opens it again at once; the encoder's own delay means
 * the frames that carry that sound come out after it opened, so none is lost.
 * A read below [silentPeak] is silence, give or take dither.
 */
internal class SoundGate(private val holdMs: Long = HOLD_MS, private val silentPeak: Int = MuteCheck.SILENT_PEAK) {
    private var lastSound = Long.MIN_VALUE

    /** One read at [nowMs] with its loudest sample [peak], or -1 when it held none. */
    fun heard(nowMs: Long, peak: Int) {
        if (peak > silentPeak) lastSound = nowMs
    }

    /** Whether frames go out at [nowMs]. */
    fun open(nowMs: Long): Boolean = lastSound != Long.MIN_VALUE && nowMs - lastSound <= holdMs

    companion object {
        const val HOLD_MS = 500L
    }
}

/**
 * Presentation times for captured sound, on the clock the screen's frames
 * use (System.nanoTime), so the computer can line the two up. Counts frames
 * from a start point and starts again from now after a gap, such as capture
 * pausing; never steps back, as the encoder needs times that only grow.
 */
internal class AudioClock(private val rate: Int, private val slackUs: Long = 200_000) {
    private var base = Long.MIN_VALUE
    private var frames = 0L

    /** The time of the first of [count] frames that a read returned at [nowUs]. */
    fun next(nowUs: Long, count: Int): Long {
        val start = nowUs - count * 1_000_000L / rate
        val expected = if (base == Long.MIN_VALUE) Long.MIN_VALUE else base + frames * 1_000_000L / rate
        if (base == Long.MIN_VALUE || start - expected > slackUs) {
            base = maxOf(start, expected)
            frames = 0
        }
        val pts = base + frames * 1_000_000L / rate
        frames += count
        return pts
    }
}

/**
 * Asks for the audio permission playback capture needs, from the note the
 * phone shows when a computer wants its sound. When Android would no longer
 * show its dialog, opens CalmOS's settings page instead.
 */
class MirrorAudioActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        MirrorAudio.permissionAnswered(applicationContext, granted)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Recreated while the dialog shows: the result follows.
        if (savedInstanceState != null) return
        MirrorAudio.cancelAsk(this)
        if (MirrorAudio.granted(this)) {
            MirrorAudio.permissionAnswered(applicationContext, true)
            return finish()
        }
        val rationale = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        if (!MirrorAudio.dialogWillShow(MirrorAudio.askedBefore(this), rationale)) {
            runCatching { startActivity(MirrorAudio.appSettings(this)) }
            return finish()
        }
        MirrorAudio.markAsked(this)
        ask.launch(Manifest.permission.RECORD_AUDIO)
    }
}
