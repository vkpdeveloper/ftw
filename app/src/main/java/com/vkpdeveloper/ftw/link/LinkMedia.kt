package com.vkpdeveloper.ftw.link

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import com.vkpdeveloper.ftw.nowplaying.NowPlayingRule
import com.vkpdeveloper.ftw.nowplaying.NowPlayingSession
import com.vkpdeveloper.ftw.nowplaying.NowPlayingWatcher
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * `media`: what home's Now playing line would show, and its controls. Reuses
 * [NowPlayingWatcher], which follows music apps' media sessions through the
 * notification listener and pushes every change.
 */
object LinkMedia {
    private val handler = Handler(Looper.getMainLooper())
    private var watcher: NowPlayingWatcher? = null
    @Volatile private var sessions: List<NowPlayingSession> = emptyList()
    private var lastSent: String? = null
    private var lastArtTitle: String? = null
    private var lastArt: String? = null

    fun start(context: Context) {
        val app = context.applicationContext
        handler.post {
            if (watcher != null) return@post
            val next = NowPlayingWatcher(app) { list ->
                sessions = list
                publish(app)
            }
            if (next.start()) watcher = next
        }
    }

    fun stop() {
        handler.post {
            watcher?.stop()
            watcher = null
            sessions = emptyList()
            lastSent = null
        }
    }

    private fun current(): NowPlayingSession? =
        NowPlayingRule.pick(sessions, SystemClock.elapsedRealtime()) { it.track }

    private fun publish(context: Context) {
        val state = state(context)
        // Position moves on its own; only send when something else changed.
        val compare = JSONObject(state.toString()).apply { remove("position") }.toString()
        if (compare == lastSent) return
        lastSent = compare
        Link.broadcast(state)
    }

    fun state(context: Context): JSONObject {
        val message = JSONObject().put("t", "media.state")
        val session = current()
        val track = session?.track ?: return message.put("playing", false).put("art", JSONObject.NULL)
        val controller = session.controller
        val metadata = controller.metadata
        val playback = controller.playbackState
        return message
            .put("playing", track.playing)
            .put("title", track.title)
            .put("artist", track.artist)
            .put("appName", LinkNotifications.label(context, controller.packageName))
            .put("pkg", controller.packageName)
            .apply {
                playback?.position?.takeIf { it >= 0 }?.let { put("position", it) }
                metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }?.let { put("duration", it) }
                put("art", art(track.title, metadata) ?: JSONObject.NULL)
            }
    }

    /** Album art as a 256 px JPEG, encoded once per track. */
    private fun art(title: String, metadata: MediaMetadata?): String? {
        if (title == lastArtTitle) return lastArt
        val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        lastArtTitle = title
        lastArt = bitmap?.let { encodeJpeg(it, 256) }
        return lastArt
    }

    fun control(context: Context, action: String) {
        val audio = context.getSystemService(AudioManager::class.java)
        when (action) {
            "volume_up" -> return audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            "volume_down" -> return audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
        }
        val controls = current()?.controller?.transportControls ?: throw LinkError.notFound("Nothing is playing")
        when (action) {
            "play" -> controls.play()
            "pause" -> controls.pause()
            "next" -> controls.skipToNext()
            "prev" -> controls.skipToPrevious()
            else -> throw LinkError.failed("Unknown action")
        }
    }

    fun encodeJpeg(bitmap: Bitmap, longSide: Int, quality: Int = 80): String {
        val scale = longSide.toFloat() / maxOf(bitmap.width, bitmap.height)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        } else bitmap
        try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    fun encodeOwnedJpeg(bitmap: Bitmap, longSide: Int, quality: Int = 80): String =
        try {
            encodeJpeg(bitmap, longSide, quality)
        } finally {
            bitmap.recycle()
        }
}
