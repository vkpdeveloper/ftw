package com.vkpdeveloper.ftw.ui.compose.screens.remote

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkError
import com.vkpdeveloper.ftw.link.LinkPeers
import com.vkpdeveloper.ftw.link.LinkRemote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the remote screen shows and sends. Presses go out one at a time, in
 * order, so a held volume button never races itself. Looks for computers
 * once a second while the screen is visible, and not at all otherwise.
 */
class RemoteModel(application: Application) : AndroidViewModel(application) {

    enum class Mode { MEDIA, SLIDES }

    enum class Status {
        /** Computers is off in Settings. */
        OFF,
        /** No computer is paired. */
        UNPAIRED,
        /** Paired, but none is connected right now. */
        WAITING,
        /** Connected, but no computer allows phone control. */
        NOT_ALLOWED,
        READY,
    }

    var mode by mutableStateOf(lastMode)
        private set
    var status by mutableStateOf(Status.WAITING)
        private set
    var computers by mutableStateOf<List<LinkRemote.Computer>>(emptyList())
        private set
    var target by mutableStateOf<LinkRemote.Computer?>(null)
        private set
    /** The computer the waiting or not-allowed text names. */
    var otherName by mutableStateOf<String?>(null)
        private set
    var actions by mutableStateOf<Set<String>>(emptySet())
        private set
    var volume by mutableStateOf<Int?>(null)
        private set
    var muted by mutableStateOf<Boolean?>(null)
        private set
    /** A short line after something did not work. Clears itself. */
    var note by mutableStateOf<String?>(null)
        private set

    private var watcher: Job? = null
    private var noteJob: Job? = null
    private val presses = Channel<Pair<String, Int?>>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_LATEST)

    init {
        viewModelScope.launch {
            for ((action, level) in presses) deliver(action, level)
        }
    }

    fun start() {
        if (watcher?.isActive == true) return
        watcher = viewModelScope.launch {
            while (isActive) {
                look()
                delay(LOOK_EVERY_MS)
            }
        }
    }

    fun stop() {
        watcher?.cancel()
        watcher = null
    }

    fun select(mode: Mode) {
        this.mode = mode
        lastMode = mode
    }

    fun pick(computer: LinkRemote.Computer) {
        lastTarget = computer.fingerprint
        if (computer.fingerprint == target?.fingerprint) return
        target = computer
        forgetState()
        viewModelScope.launch { refresh() }
    }

    fun can(action: String): Boolean = status == Status.READY && action in actions

    /** Sends [action] to the computer, after any press still on its way. */
    fun press(action: String, level: Int? = null) {
        if (status != Status.READY) return
        if (action == LinkRemote.VOLUME_SET && level != null) volume = level.coerceIn(0, 100)
        presses.trySend(action to level)
    }

    /** While a computer can take it, a volume button goes there instead of the phone's own volume. */
    fun takesVolumeKey(up: Boolean): Boolean = when (mode) {
        Mode.MEDIA -> can(if (up) LinkRemote.VOLUME_UP else LinkRemote.VOLUME_DOWN)
        Mode.SLIDES -> can(if (up) LinkRemote.SLIDE_PREV else LinkRemote.SLIDE_NEXT)
    }

    /** Held in Media, the volume keeps moving; held in Slides, it moves one slide only. */
    fun volumeKey(up: Boolean, repeat: Boolean) {
        when (mode) {
            Mode.MEDIA -> press(if (up) LinkRemote.VOLUME_UP else LinkRemote.VOLUME_DOWN)
            Mode.SLIDES -> if (!repeat) press(if (up) LinkRemote.SLIDE_PREV else LinkRemote.SLIDE_NEXT)
        }
    }

    private suspend fun look() {
        val app = getApplication<Application>()
        val seen = withContext(Dispatchers.IO) {
            LinkPeers.ensureLoaded(app)
            Seen(
                enabled = Prefs(app).companionEnabled,
                paired = LinkPeers.peers.value,
                connected = Link.readyConnections.map { it.peerName },
                remote = LinkRemote.computers(),
            )
        }
        computers = seen.remote
        val next = seen.remote.firstOrNull { it.fingerprint == target?.fingerprint }
            ?: seen.remote.firstOrNull { it.fingerprint == lastTarget }
            ?: seen.remote.firstOrNull()
        val changed = next?.fingerprint != target?.fingerprint
        target = next
        status = when {
            !seen.enabled -> Status.OFF
            seen.paired.isEmpty() -> Status.UNPAIRED
            next != null -> Status.READY
            seen.connected.isNotEmpty() -> Status.NOT_ALLOWED
            else -> Status.WAITING
        }
        otherName = when (status) {
            Status.NOT_ALLOWED -> seen.connected.firstOrNull()
            Status.WAITING -> seen.paired.maxByOrNull { it.lastSeen }?.name
            else -> null
        }
        if (changed) {
            forgetState()
            if (next != null) refresh()
        }
    }

    private suspend fun refresh() {
        val computer = target ?: return
        try {
            val info = LinkRemote.state(computer.fingerprint)
            if (target?.fingerprint != computer.fingerprint) return
            actions = info.actions
            volume = info.volume
            muted = info.muted
        } catch (e: LinkError) {
            say(e.message)
        }
    }

    private suspend fun deliver(action: String, level: Int?) {
        val computer = target ?: return
        try {
            val info = LinkRemote.control(computer.fingerprint, action, level)
            if (target?.fingerprint != computer.fingerprint) return
            info.volume?.let { volume = it }
            info.muted?.let { muted = it }
            if (action == LinkRemote.LOCK) say("${computer.name} is locked")
        } catch (e: LinkError) {
            say(e.message)
        }
    }

    private fun forgetState() {
        actions = emptySet()
        volume = null
        muted = null
    }

    private fun say(text: String?) {
        noteJob?.cancel()
        note = text?.takeIf { it.isNotBlank() } ?: "That did not work"
        noteJob = viewModelScope.launch {
            delay(NOTE_MS)
            note = null
        }
    }

    private data class Seen(
        val enabled: Boolean,
        val paired: List<com.vkpdeveloper.ftw.link.LinkPeer>,
        val connected: List<String>,
        val remote: List<LinkRemote.Computer>,
    )

    private companion object {
        const val LOOK_EVERY_MS = 1_000L
        const val NOTE_MS = 4_000L
        /** Kept while the app runs, so the remote opens how it was left. */
        var lastMode = Mode.MEDIA
        var lastTarget: String? = null
    }
}
