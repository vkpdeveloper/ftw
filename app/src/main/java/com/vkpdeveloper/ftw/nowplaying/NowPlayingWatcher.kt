package com.vkpdeveloper.ftw.nowplaying

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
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
data class NowPlayingSession(
    val controller: MediaController,
    val track: NowPlaying?,
    /** In millis; 0 when the player doesn't say. */
    val duration: Long,
    /** The player sent a cover. Read it from [controller] when needed: kept here, it would stay in memory. */
    val hasArt: Boolean,
)

internal val MediaMetadata.shownTitle: String?
    get() = getString(MediaMetadata.METADATA_KEY_TITLE) ?: description?.title?.toString()

internal val MediaMetadata.cover: Bitmap?
    get() = getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
        ?: getBitmap(MediaMetadata.METADATA_KEY_ART)
        ?: getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

/**
 * Follows the phone's media sessions through [MediaSessionManager], which only
 * answers apps holding notification access, so it reads them as FTW's one
 * notification listener. Nothing polls: the session list and each session's
 * state and metadata push changes, and one that changes what is shown hands
 * [onChange] the full list again, on the main thread. Only music apps are
 * followed (see [MusicAppRule]).
 *
 * Holds system callbacks between [start] and [stop]; always pair them.
 */
class NowPlayingWatcher(context: Context, private val onChange: (List<NowPlayingSession>) -> Unit) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context, MoneyLogNotificationListenerService::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val musicApps = MusicAppDetector(context)
    private var followed: List<Followed> = emptyList()
    private var last: List<NowPlayingSession>? = null
    private var lastShown: NowPlayingSession? = null
    private var started = false
    private val scope = MainScope()

    /** The newest session list, while its apps are still being read. */
    private var pending: List<MediaController>? = null

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        follow(list.orEmpty())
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
        followed.forEach { it.end() }
        followed = emptyList()
        last = null
        lastShown = null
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
        // Every change brings new controllers, also for the sessions already followed.
        val known = followed.associateBy { it.controller.sessionToken }.toMutableMap()
        followed = next.filter { musicApps.isMusicApp(it.packageName) }
            .map { known.remove(it.sessionToken) ?: Followed(it).apply { begin() } }
        known.values.forEach { it.end() }
        publish()
    }

    private fun publish() {
        if (!started) return
        val now = SystemClock.elapsedRealtime()
        val sessions = followed.map { it.session(now) }
        // A paused session also runs out of time, with its values still the same.
        val shown = NowPlayingRule.pick(sessions, now) { it.track }
        if (sessions == last && shown == lastShown) return
        last = sessions
        lastShown = shown
        onChange(sessions)
    }

    /**
     * One session and the values it last pushed, so an update reads nothing
     * back from the system. Keeps the words and not the [MediaMetadata], which
     * would hold the cover in memory.
     */
    private inner class Followed(val controller: MediaController) : MediaController.Callback() {
        private var state: PlaybackState? = null
        private var title: String? = null
        private var artist = ""
        private var duration = 0L
        private var hasArt = false

        /**
         * When the session was first seen not playing. A player may publish the
         * same paused state again later (a metadata refresh, say); the timeout
         * still runs from the first time.
         */
        private var pausedSince: Long? = null

        fun begin() {
            // Registered before reading, so no change falls in between.
            controller.registerCallback(this, handler)
            state = controller.playbackState
            keep(controller.metadata)
        }

        fun end() = controller.unregisterCallback(this)

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            this.state = state
            publish()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            keep(metadata)
            publish()
        }

        override fun onSessionDestroyed() {
            state = null
            publish()
        }

        private fun keep(metadata: MediaMetadata?) {
            title = metadata?.shownTitle
            artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.description?.subtitle?.toString()
                ?: ""
            duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
            hasArt = metadata?.cover != null
        }

        fun session(now: Long) = NowPlayingSession(controller, track(now), duration, hasArt)

        private fun track(now: Long): NowPlaying? {
            val state = state ?: return null
            // No content loaded, or the player gave up: nothing to control.
            if (state.state == PlaybackState.STATE_NONE || state.state == PlaybackState.STATE_ERROR) return null
            val title = title ?: return null
            val playing = state.state in PLAYING_STATES
            // A session already paused when home came back carries its own
            // stamp of when its state last changed.
            pausedSince = if (playing) null else pausedSince ?: state.lastPositionUpdateTime.takeIf { it in 1..now } ?: now
            return NowPlaying(
                title = title,
                artist = artist,
                playing = playing,
                pausedAt = pausedSince,
                canPrevious = state.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
                canNext = state.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            )
        }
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
