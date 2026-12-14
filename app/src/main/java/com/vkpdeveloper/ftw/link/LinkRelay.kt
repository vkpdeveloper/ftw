package com.vkpdeveloper.ftw.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/**
 * The phone's side of the relay (docs/companion-protocol-relay.md). While
 * Computers is on and the relay is signed in, the phone waits in the room of
 * every paired computer that has no session by any route, so that computer
 * can reach it from anywhere. On `peer` the WebSocket becomes a
 * [LinkConnection] like an accepted TCP one ([RelayPipe]).
 *
 * A phone on the same Wi-Fi as its computer holds no relay connection at all:
 * its listener closes once a session starts another way.
 */
internal object LinkRelay {
    private const val TAG = "LinkRelay"
    private const val FIRST_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 5 * 60_000L
    /** A connection this old ended normally (a NAT timeout, a relay restart): reopen at once. */
    private const val LONG_ENOUGH_MS = 60_000L

    /** Pings every 3 minutes keep a mobile network's NAT; no pong by the next ping counts as gone. */
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .socketFactory(NoDelaySockets)
            .pingInterval(3, TimeUnit.MINUTES)
            .connectTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /**
     * OkHttp leaves Nagle on, which holds the second of two quick frames until
     * the relay acks the first: up to a round trip to the data center (about
     * 60 to 120 ms through Europe) on replies followed by events.
     */
    private object NoDelaySockets : SocketFactory() {
        private val base = getDefault()
        private fun Socket.noDelay() = apply { tcpNoDelay = true }
        override fun createSocket(): Socket = base.createSocket().noDelay()
        override fun createSocket(host: String, port: Int): Socket = base.createSocket(host, port).noDelay()
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            base.createSocket(host, port, localHost, localPort).noDelay()
        override fun createSocket(host: InetAddress, port: Int): Socket = base.createSocket(host, port).noDelay()
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            base.createSocket(address, port, localAddress, localPort).noDelay()
    }

    /** Every change of state runs here, one at a time. */
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "link-relay").apply { isDaemon = true } }

    private class Slot(val fingerprint: String, val computerKey: ByteArray, val room: String) {
        var listen: Listen? = null
        var backoffMs = 0L
        var retry: ScheduledFuture<*>? = null
    }

    private val slots = HashMap<String, Slot>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var network: Network? = null
    private var daily: ScheduledFuture<*>? = null

    /** Matches the listeners to Computers, the sign-in, the paired computers and their sessions. Safe to call often. */
    fun sync(context: Context) {
        val app = context.applicationContext
        executor.execute { runCatching { reconcile(app) }.onFailure { Log.w(TAG, "Relay sync failed: ${it.javaClass.simpleName}") } }
    }

    private fun reconcile(app: Context) {
        val token = LinkRelayAuth.token(app)
        if (!Prefs(app).companionEnabled || token == null) {
            stopAll(app)
            return
        }
        watchNetwork(app)
        if (daily == null) daily = executor.scheduleWithFixedDelay({ sync(app) }, 1, 1, TimeUnit.DAYS)
        Link.scope.launch { LinkRelayAuth.refreshIfDue(app) }

        LinkPeers.ensureLoaded(app)
        val peers = LinkPeers.peers.value
        val inSession = Link.readyConnections.map { it.fingerprint }.toSet()
        val phoneKey = LinkKeys.staticKey(app).public

        val paired = peers.map { it.fingerprint }.toSet()
        slots.keys.filter { it !in paired }.forEach { fingerprint -> slots.remove(fingerprint)?.let(::drop) }

        for (peer in peers) {
            val slot = slots.getOrPut(peer.fingerprint) {
                val computerKey = LinkWire.unhex(peer.publicKey)
                Slot(peer.fingerprint, computerKey, LinkWire.relayRoom(phoneKey, computerKey))
            }
            val listen = slot.listen
            if (peer.fingerprint in inSession) {
                // A session on another route: an idle listener goes. One carrying the session stays.
                if (listen != null && !listen.reachedPeer) {
                    listen.close()
                    slot.listen = null
                }
                slot.retry?.cancel(false)
                slot.retry = null
                slot.backoffMs = 0
                continue
            }
            if (listen == null && slot.retry == null) open(app, slot, token)
        }
    }

    private fun open(app: Context, slot: Slot, token: String) {
        val listen = Listen(app, slot)
        slot.listen = listen
        val request = Request.Builder()
            .url("${BuildConfig.RELAY_URL}/v1/connect?room=${slot.room}&role=phone")
            .header("Authorization", "Bearer $token")
            .build()
        listen.socket = http.newWebSocket(request, listen)
    }

    /** On [executor]: [listen] closed. Reopens at once after a session or a long connection, else after a backoff. */
    private fun ended(app: Context, slot: Slot, listen: Listen, unauthorized: Boolean) {
        if (slot.listen !== listen) return
        slot.listen = null
        if (unauthorized) {
            // The relay no longer takes the token: signed out, as a 401 anywhere means.
            Log.i(TAG, "Relay token refused")
            LinkRelayAuth.signOut(app)
            return
        }
        val lasted = SystemClock.elapsedRealtime() - listen.openedAt >= LONG_ENOUGH_MS
        if (listen.reachedPeer || lasted) {
            slot.backoffMs = 0
            reconcile(app)
            return
        }
        slot.backoffMs = nextBackoff(slot.backoffMs)
        slot.retry = executor.schedule({
            slot.retry = null
            reconcile(app)
        }, slot.backoffMs, TimeUnit.MILLISECONDS)
    }

    /** 2 s, doubling, at most 5 minutes. */
    internal fun nextBackoff(lastMs: Long): Long =
        if (lastMs <= 0) FIRST_BACKOFF_MS else minOf(lastMs * 2, MAX_BACKOFF_MS)

    /** A new network: listeners on the old one are dead or soon will be, so every idle one starts over now. */
    private fun networkChanged(app: Context) {
        slots.values.forEach { slot ->
            slot.retry?.cancel(false)
            slot.retry = null
            slot.backoffMs = 0
            slot.listen?.takeIf { !it.reachedPeer }?.let {
                it.cancel()
                slot.listen = null
            }
        }
        reconcile(app)
    }

    private fun watchNetwork(app: Context) {
        if (networkCallback != null) return
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(available: Network) {
                executor.execute {
                    // The first call names the network the listeners already use.
                    val changed = network != null && network != available
                    network = available
                    if (changed && networkCallback === this) runCatching { networkChanged(app) }
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    private fun stopAll(app: Context) {
        slots.values.forEach(::drop)
        slots.clear()
        daily?.cancel(false)
        daily = null
        networkCallback?.let { callback ->
            runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        network = null
    }

    private fun drop(slot: Slot) {
        slot.retry?.cancel(false)
        slot.retry = null
        slot.listen?.close()
        slot.listen = null
    }

    /**
     * One WebSocket in a room, from its open to its close. Becomes the
     * [RelayPipe] of a [LinkConnection] on `peer`; that connection closing
     * closes it, and the relay closes it when the computer leaves.
     */
    private class Listen(private val app: Context, private val slot: Slot) : WebSocketListener(), RelayPipe.Socket {
        val openedAt = SystemClock.elapsedRealtime()
        @Volatile var socket: WebSocket? = null
        @Volatile var reachedPeer = false
            private set
        @Volatile private var pipe: RelayPipe? = null
        private val done = AtomicBoolean(false)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val type = runCatching { JSONObject(text).optString("t") }.getOrNull()
            when {
                type == "peer" && pipe == null -> {
                    reachedPeer = true
                    val relayPipe = RelayPipe(this, slot.computerKey)
                    pipe = relayPipe
                    Link.adopt(relayPipe)
                }
                type == "wait" -> Unit
                else -> pipe?.onText(text)
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            pipe?.onBinary(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            finish(unauthorized = false)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish(unauthorized = false)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            finish(unauthorized = response?.code == 401)

        private fun finish(unauthorized: Boolean) {
            if (!done.compareAndSet(false, true)) return
            pipe?.onClosed()
            executor.execute { runCatching { ended(app, slot, this, unauthorized) } }
        }

        override fun send(bytes: ByteArray, offset: Int, length: Int): Boolean =
            socket?.send(bytes.toByteString(offset, length)) ?: false

        override fun send(text: String): Boolean = socket?.send(text) ?: false

        /** Done with it: the relay hears a normal close. */
        override fun close() {
            socket?.close(1000, null)
        }

        /** On a network that is gone: no close handshake to wait for. */
        fun cancel() {
            socket?.cancel()
        }
    }
}
