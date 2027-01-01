package com.vkpdeveloper.ftw.link

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import com.vkpdeveloper.ftw.nowplaying.NowPlayingRule
import com.vkpdeveloper.ftw.nowplaying.NowPlayingSession
import com.vkpdeveloper.ftw.nowplaying.NowPlayingWatcher
import com.vkpdeveloper.ftw.nowplaying.cover
import com.vkpdeveloper.ftw.nowplaying.shownTitle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

    /** Builds and sends messages one at a time, in order, off the main thread. The fields below are only touched here. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val serial: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var lastSent: Shown? = null
    private var lastArtTitle: String? = null
    private var lastArt: String? = null

    /** What a computer shows, without the position: that moves on its own, so it is never a reason to send. */
    private data class Shown(
        val pkg: String = "",
        val title: String = "",
        val artist: String = "",
        val playing: Boolean = false,
        val duration: Long = 0L,
        val art: String? = null,
    )

    fun start(context: Context) {
        val app = context.applicationContext
        handler.post {
            if (watcher != null) return@post
            val next = NowPlayingWatcher(app) { list ->
                sessions = list
                val session = current()
                Link.scope.launch(serial) { publish(app, session) }
            }
            if (next.start()) watcher = next
        }
    }

    fun stop() {
        handler.post {
            watcher?.stop()
            watcher = null
            sessions = emptyList()
            Link.scope.launch(serial) { lastSent = null }
        }
    }

    private fun current(): NowPlayingSession? =
        NowPlayingRule.pick(sessions, SystemClock.elapsedRealtime()) { it.track }

    private fun publish(context: Context, session: NowPlayingSession?) {
        val shown = shownOf(session)
        if (shown == lastSent) return
        lastSent = shown
        Link.broadcast(state(context, session, shown.art))
    }

    /** Sends one computer what plays right now. */
    fun sendState(context: Context, connection: LinkConnection) {
        Link.scope.launch(serial) {
            val session = current()
            connection.send(state(context, session, shownOf(session).art))
        }
    }

    private fun shownOf(session: NowPlayingSession?): Shown {
        val track = session?.track ?: return Shown()
        return Shown(
            pkg = session.controller.packageName,
            title = track.title,
            artist = track.artist,
            playing = track.playing,
            duration = session.duration,
            art = art(track.title, session),
        )
    }

    private fun state(context: Context, session: NowPlayingSession?, art: String?): JSONObject {
        val message = JSONObject().put("t", "media.state")
        val track = session?.track ?: return message.put("playing", false).put("art", JSONObject.NULL)
        val controller = session.controller
        return message
            .put("playing", track.playing)
            .put("title", track.title)
            .put("artist", track.artist)
            .put("appName", LinkNotifications.label(context, controller.packageName))
            .put("pkg", controller.packageName)
            .apply {
                // Read, not kept: the system works out how far a playing song is at each read.
                controller.playbackState?.position?.takeIf { it >= 0 }?.let { put("position", it) }
                if (session.duration > 0) put("duration", session.duration)
                put("art", art ?: JSONObject.NULL)
            }
    }

    /** Album art as a 256 px JPEG, encoded once per track. */
    internal fun art(title: String, session: NowPlayingSession): String? {
        if (title == lastArtTitle) return lastArt
        // The player may be on its next track by now, and that cover is not this track's.
        val metadata = if (session.hasArt) session.controller.metadata?.takeIf { it.shownTitle == title } else null
        lastArt = metadata?.cover?.let { encodeJpeg(it, 256) }
        // A missing cover is not remembered: some players send the title first and the cover later.
        lastArtTitle = if (lastArt != null) title else null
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
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
