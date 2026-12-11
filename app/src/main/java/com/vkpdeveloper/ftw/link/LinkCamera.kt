package com.vkpdeveloper.ftw.link

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * `camera`: the phone's camera for a computer.
 *
 * - `camera.capture` takes one photo with the phone's camera app, or scans a
 *   document with edge detection and cropping, and sends the result back as a
 *   stream.
 * - `camera.start` streams the camera live, as H.264 in the same chunks as the
 *   screen mirror, so the computer can use the phone as a webcam.
 *
 * Every use is started on the phone: the person takes the photo, finishes the
 * scan or taps Start for the live camera. A computer can never turn the
 * camera on by itself.
 */
object LinkCamera {
    const val FEATURE = "camera"
    const val PHOTO = "photo"
    const val DOCUMENT = "document"
    const val LIVE = "live"
    /** Why a computer is refused while Settings > Computers > Camera is off. */
    const val OFF = "The camera is off in Settings > Computers"

    private const val TAG = "LinkCamera"
    private const val CHANNEL = "link_camera"
    private const val ASK_NOTIFICATION = 0x11_60
    internal const val LIVE_NOTIFICATION = 0x11_61
    private const val DIR = "camera"
    /** A request nobody answered on the phone stops blocking new ones after this. */
    private const val STALE_MS = 5 * 60_000L

    /** A computer's request waiting for the person on the phone. */
    internal class Ask(
        val connection: LinkConnection,
        val id: Int,
        val mode: String,
        val facing: String = "back",
        val maxSize: Int = 1280,
        val at: Long = System.currentTimeMillis(),
    ) {
        /** The computer stopped waiting for the live camera; Start does nothing then. */
        @Volatile var withdrawn = false
    }

    /** The request the phone is working on, from the computer's ask until it is answered. */
    @Volatile internal var pending: Ask? = null
    /** The request a camera screen already opened for, so a second tap does not open another. */
    @Volatile internal var claimed: Ask? = null
    @Volatile internal var live: WebcamSession? = null

    private val senders = Executors.newCachedThreadPool()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun available(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    /** `camera.capture`: [mode] is [PHOTO] or [DOCUMENT]. Replies later, from [delivered] or [fail]. */
    fun capture(context: Context, connection: LinkConnection, id: Int, mode: String) {
        if (mode != PHOTO && mode != DOCUMENT) throw LinkError.failed("Unknown mode $mode")
        ask(context, Ask(connection, id, mode))
    }

    /** `camera.start`: the live camera. Replies once the camera runs, from [WebcamService]. */
    fun start(context: Context, connection: LinkConnection, id: Int, facing: String, maxSize: Int) {
        ask(context, Ask(connection, id, LIVE, if (facing == "front") "front" else "back", maxSize.coerceIn(320, 1920)))
    }

    /** `camera.set` while the live camera runs. */
    fun set(connection: LinkConnection, message: JSONObject, done: (JSONObject?, LinkError?) -> Unit) {
        val session = live?.takeIf { it.connection === connection } ?: throw LinkError.notFound("The camera is not on")
        val facing = message.optString("facing").takeIf { it == "front" || it == "back" }
        val torch = if (message.has("torch")) message.optBoolean("torch") else null
        session.change(facing, torch, done)
    }

    @Synchronized
    private fun ask(context: Context, request: Ask) {
        if (!available(context)) throw LinkError.unsupported("This phone has no camera")
        // Checked here too, under the lock: the switch may go off while this request was on its way.
        if (!Prefs(context).companionCamera) throw LinkError.denied(OFF)
        val waiting = pending
        if (waiting != null && !waiting.connection.closed && System.currentTimeMillis() - waiting.at < STALE_MS) {
            throw LinkError.busy("The phone is already asking about the camera")
        }
        if (live != null) throw LinkError.busy("The camera is already on for a computer")
        // A screen still open for the old request must not answer it, or send it a photo, later.
        waiting?.withdrawn = true
        waiting?.let { if (!it.connection.closed) it.connection.replyError(it.id, LinkError.failed("Replaced by a newer request")) }
        val app = context.applicationContext
        pending = request
        val open = Intent(app, LinkCameraActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android may refuse to open it from the background; the notification is the way in then.
        showAsk(app, request, open)
        runCatching { app.startActivity(open) }
    }

    /**
     * Stops whatever [connection] started: the live camera or a request still
     * waiting. [liveOnly], for the computer's `camera.stop`, leaves a photo or
     * scan it is still waiting for alone.
     */
    @Synchronized
    fun stopFor(context: Context, connection: LinkConnection, liveOnly: Boolean = false) {
        val waiting = pending
        if (waiting?.connection === connection && (!liveOnly || waiting.mode == LIVE)) {
            waiting.withdrawn = true
            pending = null
            claimed = null
            cancelAsk(context)
        }
        live?.takeIf { it.connection === connection }?.stop(notify = false, reason = null)
    }

    /**
     * Settings > Computers > Camera went off: a request still waiting is
     * refused and the live camera stops, whichever computer asked.
     */
    @Synchronized
    fun turnedOff(context: Context) {
        pending?.let {
            it.withdrawn = true
            cancelAsk(context)
            if (!it.connection.closed) it.connection.replyError(it.id, LinkError.denied(OFF))
        }
        pending = null
        claimed = null
        live?.stop(notify = true, reason = OFF)
    }

    /** Every computer went away, or the phone stops the companion. */
    @Synchronized
    fun stop(context: Context) {
        pending?.let {
            it.withdrawn = true
            it.connection.replyError(it.id, LinkError.failed("Stopped"))
        }
        pending = null
        claimed = null
        cancelAsk(context)
        live?.stop(notify = true, reason = null)
    }

    /** [ask] is answered: it no longer blocks new requests. */
    @Synchronized
    internal fun done(ask: Ask) {
        if (pending === ask) pending = null
        if (claimed === ask) claimed = null
    }

    internal fun fail(context: Context, ask: Ask?, error: LinkError) {
        // Already answered or taken back; the notification up now may be a newer request's.
        if (ask?.withdrawn == true) return
        cancelAsk(context)
        ask?.let { done(it) }
        if (ask == null || ask.connection.closed) return
        ask.connection.replyError(ask.id, error)
    }

    /**
     * Sends a finished photo or scan to the computer that asked, then deletes
     * the copy in cache. A photo is turned upright first, so the computer
     * never needs its EXIF orientation.
     */
    internal fun delivered(context: Context, ask: Ask, uri: Uri, name: String, mime: String, pages: Int, temp: File?) {
        if (ask.withdrawn) {
            // Nobody waits for it any more: it never leaves the phone.
            temp?.delete()
            return
        }
        cancelAsk(context)
        done(ask)
        val app = context.applicationContext
        senders.execute {
            val connection = ask.connection
            try {
                if (connection.closed) return@execute
                if (temp != null && mime == "image/jpeg") upright(temp)
                val size = temp?.length() ?: sizeOf(app, uri)
                val input = app.contentResolver.openInputStream(uri) ?: throw LinkError.failed("The photo is gone")
                val stream = connection.newStreamId()
                connection.openStream(stream)
                val reply = JSONObject().put("stream", stream).put("name", name).put("size", size).put("mime", mime).put("mode", ask.mode)
                if (pages > 0) reply.put("pages", pages)
                connection.reply(ask.id, reply)
                connection.sendStream(stream, input)
            } catch (e: LinkError) {
                connection.replyError(ask.id, e)
            } catch (e: Exception) {
                Log.w(TAG, "Could not send the capture", e)
                connection.replyError(ask.id, LinkError.failed("Could not send it to the computer"))
            } finally {
                temp?.delete()
            }
        }
    }

    /** A new file in cache/camera, shared with the camera app through the FileProvider. */
    internal fun newPhotoFile(context: Context): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles { f -> f.name.startsWith("link-") && System.currentTimeMillis() - f.lastModified() > STALE_MS }
            ?.forEach { it.delete() }
        return File(dir, "link-${System.currentTimeMillis()}.jpg")
    }

    internal fun uriOf(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    internal fun nameFor(mode: String, ext: String): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd 'at' HH.mm.ss", Locale.US).format(Date())
        return "${if (mode == DOCUMENT) "Scan" else "Photo"} $stamp.$ext"
    }

    private fun sizeOf(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
    }.getOrNull() ?: runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull() ?: -1L

    /** Rewrites a JPEG whose EXIF says to rotate it, so every viewer shows it the same way up. */
    private fun upright(file: File) {
        val orientation = runCatching { ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return
        val turned = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(degrees) }, true)
        if (turned !== decoded) decoded.recycle()
        file.outputStream().use { turned.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        turned.recycle()
    }

    internal fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Phone camera for computers", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun showAsk(context: Context, request: Ask, open: Intent) {
        ensureChannel(context)
        val from = request.connection.peerName
        val title = when (request.mode) {
            DOCUMENT -> "Scan a document for $from?"
            LIVE -> "Use the camera on $from?"
            else -> "Take a photo for $from?"
        }
        val tap = PendingIntent.getActivity(context, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(title)
            .setContentText("Tap to open the camera")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(STALE_MS)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ASK_NOTIFICATION, notification) }
    }

    internal fun cancelAsk(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(ASK_NOTIFICATION) }
    }

    internal fun liveNotification(context: Context, to: String): android.app.Notification {
        ensureChannel(context)
        val stop = PendingIntent.getService(
            context,
            3,
            Intent(context, WebcamService::class.java).setAction(WebcamService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Camera on for $to")
            .setContentText("The computer sees what this camera sees")
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    /** Runs [block] on the main thread. */
    internal fun onMain(block: () -> Unit) {
        main.post(block)
    }
}

/**
 * The phone side of a camera request: asks for camera access if needed, then
 * opens the camera app, the document scanner, or the Start question for the
 * live camera. Translucent, so only those screens show.
 */
class LinkCameraActivity : ComponentActivity() {
    private var ask: LinkCamera.Ask? = null
    private var photo: File? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) proceed() else finishWith(LinkError.denied("Camera access is off for CalmOS on the phone"))
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val request = ask
        val file = photo
        if (!taken || request == null || file == null || !file.exists() || file.length() == 0L) {
            file?.delete()
            finishWith(LinkError.denied("No photo was taken on the phone"))
            return@registerForActivityResult
        }
        ask = null
        LinkCamera.delivered(this, request, LinkCamera.uriOf(this, file), LinkCamera.nameFor(LinkCamera.PHOTO, "jpg"), "image/jpeg", 0, file)
        finish()
    }

    private val scan = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val request = ask
        val scanned = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
        if (result.resultCode != RESULT_OK || request == null || scanned == null) {
            finishWith(LinkError.denied("The scan was cancelled on the phone"))
            return@registerForActivityResult
        }
        val pages = scanned.pages.orEmpty()
        val pdf = scanned.pdf
        ask = null
        // One page goes as a picture, so it pastes anywhere; more go as one PDF.
        when {
            pages.size == 1 -> LinkCamera.delivered(this, request, pages[0].imageUri, LinkCamera.nameFor(LinkCamera.DOCUMENT, "jpg"), "image/jpeg", 1, null)
            pdf != null -> LinkCamera.delivered(this, request, pdf.uri, LinkCamera.nameFor(LinkCamera.DOCUMENT, "pdf"), "application/pdf", pdf.pageCount, null)
            else -> LinkCamera.fail(this, request, LinkError.failed("The scan came back empty"))
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Back from the camera app after Android recreated this screen; the result follows.
            // Only the request this screen was opened for: a newer one may be another computer's.
            ask = LinkCamera.pending?.takeIf {
                !it.withdrawn &&
                    it.id == savedInstanceState.getInt(KEY_ASK_ID, -1) &&
                    it.mode == savedInstanceState.getString(KEY_ASK_MODE) &&
                    it.connection.fingerprint == savedInstanceState.getString(KEY_ASK_FROM)
            }
            photo = savedInstanceState.getString(KEY_PHOTO)?.let(::File)
            return
        }
        val request = LinkCamera.pending
        // Opened from the notification while the first screen is still up, or after it was answered.
        if (request == null || LinkCamera.claimed === request) return finish()
        LinkCamera.claimed = request
        ask = request
        // This screen answers the request now, so the notification that leads here is done.
        LinkCamera.cancelAsk(this)
        if (request.mode == LinkCamera.DOCUMENT) {
            startScan()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            proceed()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photo?.let { outState.putString(KEY_PHOTO, it.absolutePath) }
        ask?.let {
            outState.putInt(KEY_ASK_ID, it.id)
            outState.putString(KEY_ASK_MODE, it.mode)
            outState.putString(KEY_ASK_FROM, it.connection.fingerprint)
        }
    }

    private fun proceed() {
        when (ask?.mode) {
            LinkCamera.PHOTO -> takePhoto()
            LinkCamera.LIVE -> confirmLive()
            else -> finish()
        }
    }

    private fun takePhoto() {
        val file = LinkCamera.newPhotoFile(this)
        photo = file
        runCatching { takePicture.launch(LinkCamera.uriOf(this, file)) }.onFailure {
            Log.w("LinkCamera", "No camera app", it)
            finishWith(LinkError.unsupported("No camera app on the phone can take the photo"))
        }
    }

    private fun startScan() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(false)
            .setPageLimit(20)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG, GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { sender -> scan.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener {
                Log.w("LinkCamera", "No document scanner", it)
                finishWith(LinkError.unsupported("This phone can't scan documents. It needs Google Play services."))
            }
    }

    private fun confirmLive() {
        val request = ask ?: return finish()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Use this camera on ${request.connection.peerName}?")
            .setMessage("The computer can show it and use it in video calls. It stays on until you stop it here or on the computer.")
            .setPositiveButton("Start") { _, _ -> startLive(request) }
            .setNegativeButton("Not now") { _, _ -> finishWith(LinkError.denied("The camera was not allowed on the phone")) }
            .setOnCancelListener { finishWith(LinkError.denied("The camera was not allowed on the phone")) }
            .show()
    }

    private fun startLive(request: LinkCamera.Ask) {
        ask = null
        if (request.withdrawn) return finish()
        if (LinkCamera.live != null) {
            LinkCamera.fail(this, request, LinkError.busy("The camera is already on for a computer"))
            return finish()
        }
        WebcamService.waiting = request
        // This screen is in front, so Android lets the camera service start. It
        // stays open until the service is in the foreground, then closes.
        WebcamService.onSettled = { finish() }
        runCatching { ContextCompat.startForegroundService(this, Intent(this, WebcamService::class.java)) }.onFailure {
            WebcamService.waiting = null
            WebcamService.onSettled = null
            LinkCamera.fail(this, request, LinkError.failed("Could not start the camera"))
            finish()
        }
        window.decorView.postDelayed({ if (!isFinishing) finish() }, 5_000)
    }

    private fun finishWith(error: LinkError) {
        LinkCamera.fail(this, ask, error)
        ask = null
        finish()
    }

    override fun onDestroy() {
        // Closed without an answer (back, or swiped away): the computer stops waiting.
        if (isFinishing && ask != null) LinkCamera.fail(this, ask, LinkError.denied("Cancelled on the phone"))
        if (isFinishing) ask = null
        super.onDestroy()
    }

    private companion object {
        const val KEY_PHOTO = "photo"
        const val KEY_ASK_ID = "askId"
        const val KEY_ASK_MODE = "askMode"
        const val KEY_ASK_FROM = "askFrom"
    }
}
