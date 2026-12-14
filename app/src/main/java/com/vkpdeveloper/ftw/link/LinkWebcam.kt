package com.vkpdeveloper.ftw.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * The phone's camera as a webcam: Camera2 straight into an H.264 encoder,
 * sent as one stream in the screen mirror's chunk format (8-byte header with
 * flags and presentation time, then Annex-B bytes). Frames come out in the
 * sensor's own orientation; `rotation` says how far the computer turns them
 * clockwise to stand upright, and `camera.state` sends it again when the
 * phone turns.
 */
@SuppressLint("MissingPermission")
internal class WebcamSession(
    private val context: Context,
    val connection: LinkConnection,
    private var facing: String,
    private val maxSize: Int,
    private val onEnd: (WebcamSession) -> Unit,
) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("link-camera").apply { start() }
    private val handler = Handler(thread.looper)
    /** "back" and "front" to camera ids, the first of each. */
    private val cameras: Map<String, String> = findCameras()
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var device: CameraDevice? = null
    private var capture: CameraCaptureSession? = null
    private var cameraId: String? = null
    private var orientation: OrientationEventListener? = null
    @Volatile private var deviceDegrees = 0
    @Volatile private var stopped = false
    @Volatile private var announced = false
    private var bitrate = 0
    private val keyAsks = KeyFrameAsks()
    @Volatile var torch = false
        private set
    var stream = 0
        private set
    var width = 0
        private set
    var height = 0
        private set

    /** Opens the camera and the encoder; [onReady] replies to the computer, before any chunk goes out. */
    fun begin(onReady: (LinkError?) -> Unit) {
        val posted = handler.post {
            val ready = once(onReady)
            try {
                val id = cameras[facing] ?: cameras.values.firstOrNull() ?: throw LinkError.unsupported("No camera found")
                facing = cameras.entries.first { it.value == id }.key
                val size = pickSize()
                width = size.width
                height = size.height
                bitrate = (width * height * 5).coerceIn(1_500_000, 8_000_000)
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                    // A computer that asks for key frames (camera.key) gets one when it needs one, so the encoder's own are only a safety net.
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameSeconds(KEY_ASKS_FEATURE in connection.remoteFeatures))
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setInteger(
                        MediaFormat.KEY_LEVEL,
                        if (width * height > 1280 * 720) MediaCodecInfo.CodecProfileLevel.AVCLevel4 else MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                    )
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                }
                val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = encoder.createInputSurface()
                encoder.start()
                codec = encoder
                LiveWifi.hold(context, this)
                stream = connection.newStreamId()
                connection.openStream(stream)
                watchOrientation()
                open(id) { error ->
                    if (error != null) {
                        ready(error)
                        stop(notify = false, reason = null)
                    } else {
                        ready(null)
                        announced = true
                        Thread({ drain(encoder) }, "link-camera-send").start()
                    }
                }
            } catch (e: LinkError) {
                ready(e)
                stop(notify = false, reason = null)
            } catch (e: Exception) {
                Log.w(TAG, "Could not start the camera", e)
                ready(LinkError.failed("Could not start the camera"))
                stop(notify = false, reason = null)
            }
        }
        // Stopped before it began: the computer still gets an answer.
        if (!posted) onReady(LinkError.failed("The camera stopped"))
    }

    /** `camera.set`: another camera, or the torch on or off. Answers with the new state. */
    fun change(newFacing: String?, newTorch: Boolean?, done: (JSONObject?, LinkError?) -> Unit) {
        handler.post {
            val answer = once<Pair<JSONObject?, LinkError?>> { (state, error) -> done(state, error) }
            if (stopped) return@post answer(null to LinkError.notFound("The camera is not on"))
            if (newTorch != null) torch = newTorch && hasTorch()
            val wanted = newFacing?.takeIf { cameras[it] != null && cameras[it] != cameraId }
            if (wanted == null) {
                runCatching { repeat() }
                return@post answer(state() to null)
            }
            val id = cameras.getValue(wanted)
            facing = wanted
            if (facing == "front") torch = false
            runCatching { capture?.close() }
            runCatching { device?.close() }
            capture = null
            device = null
            open(id) { error ->
                if (error != null) {
                    answer(null to error)
                    stop(notify = true, reason = "The camera stopped while switching")
                } else {
                    requestKeyFrame()
                    answer(state() to null)
                }
            }
        }
    }

    /** What the computer shows: how to turn the picture, which camera, the torch. */
    fun state(): JSONObject = JSONObject()
        .put("rotation", rotation())
        .put("facing", facing)
        .put("torch", torch)
        .put("hasTorch", hasTorch())
        .put("canSwitch", cameras.size > 1)

    private fun open(id: String, done: (LinkError?) -> Unit) {
        val result = once(done)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return result(LinkError.denied("Camera access is off for CalmOS on the phone"))
        }
        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (stopped) return camera.close()
                    device = camera
                    cameraId = id
                    configure(camera, result)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (device === camera) stop(notify = true, reason = "Another app took the camera")
                    result(LinkError.busy("Another app is using the camera"))
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (device === camera) stop(notify = true, reason = "The camera stopped")
                    result(
                        if (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) LinkError.busy("Another app is using the camera")
                        else if (error == ERROR_CAMERA_DISABLED) LinkError.denied("The camera is turned off on the phone")
                        else LinkError.failed("The camera did not open"),
                    )
                }
            }, handler)
        } catch (e: SecurityException) {
            result(LinkError.denied("Camera access is off for CalmOS on the phone"))
        } catch (e: Exception) {
            Log.w(TAG, "openCamera failed", e)
            result(LinkError.failed("The camera did not open"))
        }
    }

    @Suppress("DEPRECATION")
    private fun configure(camera: CameraDevice, done: (LinkError?) -> Unit) {
        val target = surface ?: return done(LinkError.failed("The camera stopped"))
        camera.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (stopped) return session.close()
                capture = session
                try {
                    repeat()
                    done(null)
                } catch (e: Exception) {
                    Log.w(TAG, "Repeating request failed", e)
                    done(LinkError.failed("The camera did not start"))
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                done(LinkError.failed("The camera can't run at ${width}x$height"))
            }
        }, handler)
    }

    private fun repeat() {
        val camera = device ?: return
        val session = capture ?: return
        val target = surface ?: return
        val chars = manager.getCameraCharacteristics(camera.id)
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(target)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            val focus = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            if (focus?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true) {
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
            fpsRange(chars)?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            set(CaptureRequest.FLASH_MODE, if (torch && hasTorch()) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        }
        session.setRepeatingRequest(request.build(), null, handler)
    }

    private fun drain(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val gate = LiveVideoGate()
        val chunk = ByteArray(LinkWire.MAX_CHUNK)
        while (!stopped && !connection.closed) {
            val index = try {
                encoder.dequeueOutputBuffer(info, 100_000)
            } catch (e: IllegalStateException) {
                break
            }
            if (index < 0) continue
            val buffer = runCatching { encoder.getOutputBuffer(index) }.getOrNull()
            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            if (buffer != null && info.size > 0) {
                val liveAck = LiveVideoGate.FEATURE in connection.remoteFeatures
                val step = gate.step(config, key, info.size, connection.unacked(stream), liveAck, bitrate, SystemClock.elapsedRealtime())
                if (step.askKey) requestKeyFrame()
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
                        if (!connection.sendChunk(stream, chunk, 0, HEADER + take, wait = false)) break
                        left -= take
                        first = false
                    }
                }
            }
            runCatching { encoder.releaseOutputBuffer(index, false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        stop(notify = true, reason = null)
    }

    /** `camera.key`: the computer lost its picture and wants a key frame to start again from. */
    fun wantKey() {
        if (keyAsks.take(SystemClock.elapsedRealtime())) requestKeyFrame()
    }

    private fun requestKeyFrame() {
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    private fun watchOrientation() {
        LinkCamera.onMain {
            if (stopped) return@onMain
            val listener = object : OrientationEventListener(context) {
                override fun onOrientationChanged(degrees: Int) {
                    if (degrees == ORIENTATION_UNKNOWN) return
                    val snapped = WebcamMath.snap(degrees, deviceDegrees)
                    if (snapped == deviceDegrees) return
                    deviceDegrees = snapped
                    if (announced && !stopped && !connection.closed) connection.send(state().put("t", "camera.state"))
                }
            }
            if (listener.canDetectOrientation()) listener.enable()
            orientation = listener
        }
    }

    private fun rotation(): Int {
        val id = cameraId ?: cameras[facing] ?: return 0
        val sensor = runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) }.getOrNull() ?: 90
        return WebcamMath.rotation(sensor, deviceDegrees, front = facing == "front")
    }

    private fun hasTorch(): Boolean {
        val id = cameraId ?: cameras[facing] ?: return false
        return runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) }.getOrNull() == true
    }

    private fun findCameras(): Map<String, String> {
        val found = linkedMapOf<String, String>()
        for (id in runCatching { manager.cameraIdList }.getOrDefault(emptyArray())) {
            val lens = runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) }.getOrNull()
            val name = when (lens) {
                CameraCharacteristics.LENS_FACING_BACK -> "back"
                CameraCharacteristics.LENS_FACING_FRONT -> "front"
                else -> "external"
            }
            if (name !in found) found[name] = id
        }
        return found
    }

    private fun pickSize(): Size {
        val perCamera = cameras.values.mapNotNull { id ->
            runCatching {
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(MediaCodec::class.java)?.map { it.width to it.height }?.toSet()
            }.getOrNull()
        }
        val (w, h) = WebcamMath.pickSize(perCamera, maxSize)
        return Size(w, h)
    }

    private fun fpsRange(chars: CameraCharacteristics): Range<Int>? {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        return ranges.filter { it.upper == FPS }.maxByOrNull { it.lower }
            ?: ranges.filter { it.upper <= FPS }.maxByOrNull { it.upper * 100 + it.lower }
    }

    @Synchronized
    fun stop(notify: Boolean, reason: String?) {
        if (stopped) return
        stopped = true
        LinkCamera.onMain {
            orientation?.disable()
            orientation = null
        }
        runCatching { capture?.close() }
        runCatching { device?.close() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { surface?.release() }
        LiveWifi.release(this)
        capture = null
        device = null
        codec = null
        thread.quitSafely()
        if (!connection.closed && announced) {
            connection.endStream(stream, null)
            if (notify) connection.send(JSONObject().put("t", "camera.stop").apply { if (reason != null) put("reason", reason) })
        }
        onEnd(this)
    }

    internal companion object {
        const val TAG = "WebcamSession"
        const val HEADER = 8
        const val FPS = 30

        /**
         * Listed by computers that ask for a key frame (`camera.key`) whenever
         * their picture or their camera for meeting apps waits for one. Older
         * computers that ack live video ask only for their picture, and their
         * camera for meeting apps waits for the encoder's own.
         */
        const val KEY_ASKS_FEATURE = "cameraKeys"

        /**
         * Seconds between the encoder's own key frames. A computer that lists
         * [KEY_ASKS_FEATURE] asks for one whenever it needs one, so for it they
         * come every few seconds: each is several times a normal frame. Other
         * computers keep one a second to catch up fast.
         */
        fun keyFrameSeconds(asksForKeys: Boolean): Int = if (asksForKeys) 5 else 1

        /** A callback that runs only the first time. */
        fun <T> once(block: (T) -> Unit): (T) -> Unit {
            var called = false
            return { value ->
                if (!called) {
                    called = true
                    block(value)
                }
            }
        }
    }
}

/** The webcam's sums, apart from Android so tests can check them. */
internal object WebcamMath {
    /**
     * How far to turn a frame clockwise so it stands upright, as Camera2's
     * JPEG orientation: [sensor] is the sensor's orientation, [device] how far
     * the phone is turned clockwise from its natural way up.
     */
    fun rotation(sensor: Int, device: Int, front: Boolean): Int {
        val turn = if (front) -device else device
        return ((sensor + turn) % 360 + 360) % 360
    }

    /** The phone's turn to the nearest quarter, changed only once it is within 30 degrees of a new one. */
    fun snap(degrees: Int, current: Int): Int {
        val nearest = ((degrees + 45) / 90 * 90) % 360
        val off = Math.abs(((degrees - nearest + 540) % 360) - 180)
        return if (off > 30) current else nearest
    }

    /**
     * The largest size every camera can send to an encoder, no longer than
     * [maxSize] on its long side, 16:9 when there is one. Shared by all
     * cameras so switching never changes the stream's size.
     */
    fun pickSize(perCamera: List<Set<Pair<Int, Int>>>, maxSize: Int): Pair<Int, Int> {
        val common = (perCamera.reduceOrNull { a, b -> a intersect b }.orEmpty())
            .ifEmpty { perCamera.firstOrNull().orEmpty() }
            .filter { (w, h) -> w % 2 == 0 && h % 2 == 0 }
        val fits = common.filter { (w, h) -> maxOf(w, h) <= maxSize }
        val wide = fits.filter { (w, h) -> w * 9 == h * 16 || h * 9 == w * 16 }
        return wide.ifEmpty { fits }.maxByOrNull { (w, h) -> w * h }
            ?: common.minByOrNull { (w, h) -> w * h }
            ?: (1280 to 720)
    }
}

/**
 * The camera foreground service Android requires while the phone streams its
 * camera. Started only from [LinkCameraActivity] after the person taps Start,
 * so the app is in front, as Android 11 and later need for camera access.
 */
class WebcamService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LinkCamera.live?.stop(notify = true, reason = "Stopped on the phone")
            stopSelf()
            return START_NOT_STICKY
        }
        val request = waiting
        waiting = null
        if (request == null || request.connection.closed || request.withdrawn) {
            request?.let { LinkCamera.done(it) }
            settle()
            stopSelf()
            return START_NOT_STICKY
        }
        LinkCamera.live?.let { running ->
            // One live camera at a time; a second Start must not orphan the first session. Android
            // still wants startForeground after startForegroundService, so the running one's notice stays.
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
            runCatching { ServiceCompat.startForeground(this, LinkCamera.LIVE_NOTIFICATION, LinkCamera.liveNotification(this, running.connection.peerName), type) }
            LinkCamera.fail(this, request, LinkError.busy("The camera is already on for a computer"))
            settle()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
        try {
            ServiceCompat.startForeground(this, LinkCamera.LIVE_NOTIFICATION, LinkCamera.liveNotification(this, request.connection.peerName), type)
        } catch (e: Exception) {
            Log.w("WebcamService", "Could not go to the foreground", e)
            LinkCamera.fail(this, request, LinkError.failed("Android did not let the camera start"))
            settle()
            stopSelf()
            return START_NOT_STICKY
        }
        settle()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "calmos:camera")
            .apply { acquire(MAX_SESSION_MS) }
        val session = WebcamSession(applicationContext, request.connection, request.facing, request.maxSize) { ended ->
            LinkCamera.onMain {
                if (LinkCamera.live === ended) LinkCamera.live = null
                stopSelf()
            }
        }
        LinkCamera.live = session
        LinkCamera.done(request)
        // Taken back while this got ready (the Camera switch went off, or the computer stopped asking).
        if (request.withdrawn) {
            session.stop(notify = false, reason = null)
            return START_NOT_STICKY
        }
        session.begin { error ->
            if (error != null) {
                request.connection.replyError(request.id, error)
            } else {
                request.connection.reply(
                    request.id,
                    session.state().put("stream", session.stream).put("width", session.width).put("height", session.height).put("codec", "avc")
                        .put("keyFrames", true),
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun settle() {
        val done = onSettled
        onSettled = null
        if (done != null) LinkCamera.onMain(done)
    }

    override fun onDestroy() {
        LinkCamera.live?.stop(notify = true, reason = null)
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "stop"
        private const val MAX_SESSION_MS = 4 * 60 * 60_000L

        /** The request the activity hands over when the person taps Start. */
        @Volatile internal var waiting: LinkCamera.Ask? = null
        /** Closes the activity once the service is in the foreground (or failed to be). */
        @Volatile internal var onSettled: (() -> Unit)? = null
    }
}
