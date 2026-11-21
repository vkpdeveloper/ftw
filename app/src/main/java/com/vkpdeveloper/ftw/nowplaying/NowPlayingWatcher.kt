package com.vkpdeveloper.ftw.nowplaying

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A live media session and what home would show for it. */
class NowPlayingSession(val controller: MediaController, val track: NowPlaying?)

/**
 * Follows the phone's media sessions through [MediaSessionManager], which only
 * answers apps holding notification access, so it reads them as FTW's one
 * notification listener. Nothing polls: the session list and each session's
 * state and metadata push changes, and every change hands [onChange] the full
 * list again, on the main thread. Only music apps are followed (see [MusicAppRule]).
 *
 * Holds system callbacks between [start] and [stop]; always pair them.
 */
class NowPlayingWatcher(context: Context, private val onChange: (List<NowPlayingSession>) -> Unit) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context, MoneyLogNotificationListenerService::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val musicApps = MusicAppDetector(context)
    private var controllers: List<MediaController> = emptyList()
    private var started = false
    private val scope = MainScope()

    /** The newest session list, while its apps are still being read. */
    private var pending: List<MediaController>? = null

    /**
     * When each session was first seen not playing. A player may publish the
     * same paused state again later (a metadata refresh, say); the timeout
     * still runs from the first time.
     */
    private val pausedSince = HashMap<MediaSession.Token, Long>()

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        follow(list.orEmpty())
    }

    private val sessionChanged = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() = publish()
    }

    /** False when notification access is off; nothing is registered then. */
    fun start(): Boolean {
        if (started) return true
        val sessions = try {
            manager.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler)
            manager.getActiveSessions(listener)
        } catch (_: SecurityException) {
            runCatching { manager.removeOnActiveSessionsChangedListener(sessionsChanged) }
            return false
        }
        started = true
        follow(sessions)
        return true
    }

    fun stop() {
        if (!started) return
        started = false
        scope.coroutineContext.cancelChildren()
        pending = null
        manager.removeOnActiveSessionsChangedListener(sessionsChanged)
        controllers.forEach { it.unregisterCallback(sessionChanged) }
        controllers = emptyList()
        pausedSince.clear()
    }

    private fun follow(next: List<MediaController>) {
        if (!started) return
        // A package seen for the first time needs package manager calls; make
        // them off the main thread, then follow the newest list.
        val unread = next.map { it.packageName }.distinct().filter { musicApps.known(it) == null }
        if (unread.isNotEmpty()) {
            pending = next
            scope.launch {
                withContext(Dispatchers.IO) { unread.forEach(musicApps::isMusicApp) }
                if (pending === next) follow(next)
            }
            return
        }
        pending = null
        controllers.forEach { it.unregisterCallback(sessionChanged) }
        controllers = next.filter { musicApps.isMusicApp(it.packageName) }
        controllers.forEach { it.registerCallback(sessionChanged, handler) }
        pausedSince.keys.retainAll(controllers.map { it.sessionToken }.toSet())
        publish()
    }

    private fun publish() {
        if (!started) return
        val now = SystemClock.elapsedRealtime()
        onChange(controllers.map { NowPlayingSession(it, trackOf(it, now)) })
    }

    private fun trackOf(controller: MediaController, now: Long): NowPlaying? {
        val state = controller.playbackState ?: return null
        // No content loaded, or the player gave up: nothing to control.
        if (state.state == PlaybackState.STATE_NONE || state.state == PlaybackState.STATE_ERROR) return null
        val metadata = controller.metadata ?: return null
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.description?.title?.toString()
            ?: return null
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.description?.subtitle?.toString()
            ?: ""
        val playing = state.state in PLAYING_STATES
        val token = controller.sessionToken
        val pausedAt = if (playing) {
            pausedSince.remove(token)
            null
        } else {
            // A session already paused when home came back carries its own
            // stamp of when its state last changed.
            pausedSince.getOrPut(token) { state.lastPositionUpdateTime.takeIf { it in 1..now } ?: now }
        }
        return NowPlaying(
            title = title,
            artist = artist,
            playing = playing,
            pausedAt = pausedAt,
            canPrevious = state.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
            canNext = state.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
        )
    }

    private companion object {
        /** Everything but paused and stopped reads as playing: show pause. */
        val PLAYING_STATES = setOf(
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
        )
    }
}
