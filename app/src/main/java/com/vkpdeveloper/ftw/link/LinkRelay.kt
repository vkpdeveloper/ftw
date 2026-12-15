package com.vkpdeveloper.ftw.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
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
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/** A device signed in to the relay with the same Google account, connected now. [key] is its static public key, hex. */
internal data class RelayDevice(val key: String, val name: String, val platform: String, val role: String, val since: Long) {
    val isComputer: Boolean get() = role == "computer"
    val platformLabel: String get() = platformLabel(platform)
}

/** What the relay sends on the account connection, as the phone reads it. */
internal sealed interface RelaySignal {
    /** Every device on the account connected now, this phone included. */
    data class Devices(val devices: List<RelayDevice>) : RelaySignal

    /** The computer [from] waits in their room in [region]; [pair]: to pair. */
    data class Call(val from: String, val region: String, val pair: Boolean) : RelaySignal

    companion object {
        private val KEY = Regex("^[0-9a-f]{64}$")
        private val REGION = Regex("^[a-z-]{1,16}$")
        private val ROLES = setOf("phone", "computer")

        /** A text from the relay, or null for anything else (a computer's `pair` included, which never comes to a phone). */
        fun parse(text: String): RelaySignal? {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            return when (json.optString("t")) {
                "devices" -> {
                    val list = json.optJSONArray("devices") ?: return null
                    Devices((0 until list.length()).mapNotNull { device(list.optJSONObject(it)) })
                }
                "call" -> {
                    val from = json.optString("from")
                    val region = json.optString("region")
                    if (KEY.matches(from) && REGION.matches(region)) Call(from, region, json.optBoolean("pair")) else null
                }
                else -> null
            }
        }

        private fun device(json: JSONObject?): RelayDevice? {
            json ?: return null
            val key = json.optString("key")
            val role = json.optString("role")
            if (!KEY.matches(key) || role !in ROLES) return null
            return RelayDevice(
                key = key,
                name = json.optString("name").take(64).ifBlank { if (role == "phone") "Phone" else "Computer" },
                platform = json.optString("platform").take(16),
                role = role,
                since = json.optLong("since"),
            )
        }
    }
}

/**
 * The phone's side of the relay (docs/companion-protocol-relay.md). While
 * Computers is on and the relay is signed in, the phone holds one account
 * connection: through it, it sees the account's other devices ([devices]),
 * answers a computer's call by joining their room ([RelayCalls]), and asks a
 * computer to pair ([askToPair]). Nothing waits in a room: a computer calls
 * when it wants the phone.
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

    private val mutableDevices = MutableStateFlow<List<RelayDevice>>(emptyList())
    /** Every device on the account connected now, this phone included. Empty while the account connection is not up. */
    val devices: StateFlow<List<RelayDevice>> = mutableDevices

    @Volatile private var account: AccountSocket? = null
    private var backoffMs = 0L
    private var retry: ScheduledFuture<*>? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var network: Network? = null
    /** The Wi-Fi and mobile networks, under a VPN ([watchNetwork]). */
    private var physicalCallback: ConnectivityManager.NetworkCallback? = null
    private var daily: ScheduledFuture<*>? = null
    private val calls = RelayCalls(open = { request, listener -> http.newWebSocket(request, listener) }, timer = executor)

    /** Holds the account connection while Computers is on and the relay is signed in. Safe to call often. */
    fun sync(context: Context) {
        val app = context.applicationContext
        executor.execute { runCatching { reconcile(app) }.onFailure { Log.w(TAG, "Relay sync failed: ${it.javaClass.simpleName}") } }
    }

    /**
     * Settings > Computers: asks the computer [device] to pair, the person
     * confirming on it (Pairing over the relay). False while the account
     * connection is not up.
     */
    fun askToPair(device: RelayDevice): Boolean {
        val socket = account?.takeIf { it.isOpen }?.socket ?: return false
        Link.askRelayPairing(device.key, device.name)
        if (socket.send(JSONObject().put("t", "pair").put("to", device.key).toString())) return true
        Link.endRelayPairing()
        return false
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
        if (account == null && retry == null) openAccount(app, token)
    }

    private fun openAccount(app: Context, token: String) {
        val key = LinkWire.hex(LinkKeys.staticKey(app).public)
        val request = Request.Builder()
            .url(accountUrl(BuildConfig.RELAY_URL, key, Link.phoneName(app)))
            .header("Authorization", "Bearer $token")
            .build()
        val socket = AccountSocket(app)
        account = socket
        socket.socket = http.newWebSocket(request, socket)
    }

    /** `GET /v1/account` for this phone; OkHttp percent-encodes the name. */
    internal fun accountUrl(base: String, key: String, name: String): HttpUrl =
        "$base/v1/account".toHttpUrl().newBuilder()
            .addQueryParameter("key", key)
            .addQueryParameter("role", "phone")
            .addQueryParameter("platform", "android")
            .addQueryParameter("name", name.filterNot { it.isISOControl() }.take(64))
            .build()

    /** On [executor]: [socket] closed. Reopens at once after a long connection, else after a backoff. */
    private fun ended(app: Context, socket: AccountSocket, unauthorized: Boolean) {
        if (account !== socket) return
        account = null
        mutableDevices.value = emptyList()
        if (unauthorized) {
            // The relay no longer takes the token: signed out, as a 401 anywhere means.
            Log.i(TAG, "Relay token refused")
            LinkRelayAuth.signOut(app)
            return
        }
        if (socket.lasted) {
            backoffMs = 0
            reconcile(app)
            return
        }
        backoffMs = nextBackoff(backoffMs)
        retry = executor.schedule({
            retry = null
            reconcile(app)
        }, backoffMs, TimeUnit.MILLISECONDS)
    }

    /** 2 s, doubling, at most 5 minutes. */
    internal fun nextBackoff(lastMs: Long): Long =
        if (lastMs <= 0) FIRST_BACKOFF_MS else minOf(lastMs * 2, MAX_BACKOFF_MS)

    /** On [executor]: a signal on the account connection. */
    internal fun onSignal(app: Context, signal: RelaySignal) {
        when (signal) {
            is RelaySignal.Devices -> mutableDevices.value = signal.devices
            is RelaySignal.Call -> {
                val token = LinkRelayAuth.token(app) ?: return
                val name = mutableDevices.value.firstOrNull { it.key == signal.from }?.name ?: "Computer"
                calls.answer(app, signal, LinkKeys.staticKey(app).public, token, name)
            }
        }
    }

    /**
     * A new network: the account connection on the old one is dead or soon
     * will be, so it starts over now, and so does a room still being joined.
     * The computer sees this phone come back and calls again.
     */
    private fun networkChanged(app: Context) {
        retry?.cancel(false)
        retry = null
        backoffMs = 0
        account?.let {
            account = null
            it.cancel()
            mutableDevices.value = emptyList()
        }
        calls.dropWaiting()
        reconcile(app)
    }

    /** Each callback that is not registered yet is tried again next time. */
    private fun watchNetwork(app: Context) {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        if (networkCallback == null) watchDefaultNetwork(app, cm)
        if (physicalCallback == null) watchPhysicalNetworks(app, cm)
    }

    private fun watchDefaultNetwork(app: Context, cm: ConnectivityManager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(available: Network) {
                executor.execute {
                    // The first call names the network the connection already uses.
                    val changed = network != null && network != available
                    network = available
                    if (changed && networkCallback === this) runCatching { networkChanged(app) }
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    private fun watchPhysicalNetworks(app: Context, cm: ConnectivityManager) {
        // Behind a VPN such as Tailscale the default network stays the VPN when the Wi-Fi goes, and the
        // account connection over the Wi-Fi dies without a word: a Wi-Fi or mobile network lost starts it
        // over, and one that comes while a retry waits brings the retry now.
        val physical = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(lost: Network) {
                executor.execute { if (physicalCallback === this && behindVpn(cm)) runCatching { networkChanged(app) } }
            }

            override fun onAvailable(available: Network) {
                executor.execute { if (physicalCallback === this && retry != null) runCatching { networkChanged(app) } }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching { cm.registerNetworkCallback(request, physical) }.onSuccess { physicalCallback = physical }
    }

    private fun behindVpn(cm: ConnectivityManager): Boolean =
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    private fun stopAll(app: Context) {
        retry?.cancel(false)
        retry = null
        backoffMs = 0
        account?.let {
            account = null
            it.close()
        }
        mutableDevices.value = emptyList()
        calls.closeAll()
        Link.endRelayPairing()
        daily?.cancel(false)
        daily = null
        listOfNotNull(networkCallback, physicalCallback).forEach { callback ->
            runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        physicalCallback = null
        network = null
    }

    /** The account connection, from its open to its close. */
    private class AccountSocket(private val app: Context) : WebSocketListener() {
        @Volatile var socket: WebSocket? = null
        @Volatile var isOpen = false
            private set
        @Volatile private var openedAt = 0L
        private val done = AtomicBoolean(false)

        val lasted: Boolean get() = openedAt > 0 && SystemClock.elapsedRealtime() - openedAt >= LONG_ENOUGH_MS

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            openedAt = SystemClock.elapsedRealtime()
            isOpen = true
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val signal = RelaySignal.parse(text) ?: return
            executor.execute { if (account === this) runCatching { onSignal(app, signal) } }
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
            isOpen = false
            executor.execute { runCatching { ended(app, this, unauthorized) } }
        }

        fun close() {
            socket?.close(1000, null)
        }

        /** On a network that is gone: no close handshake to wait for. */
        fun cancel() {
            socket?.cancel()
        }
    }
}

/**
 * The phone's room connections (docs/companion-protocol-relay.md, "Phone:
 * answers"): one per computer that called, from its call to the end of the
 * session that follows. [open] opens a WebSocket; [timer] gives up on a room
 * that shows no `peer`.
 */
internal class RelayCalls(
    private val open: (Request, WebSocketListener) -> WebSocket,
    private val timer: ScheduledExecutorService,
    private val baseUrl: String = BuildConfig.RELAY_URL,
) {
    private val joins = HashMap<String, Join>()

    /**
     * Answers [call] by joining its room, as the phone, in the call's region.
     * A call from a computer this phone is not paired with is answered only to
     * pair, and only while no other computer's pairing window is open. A call
     * while a join for that computer is still connecting is the same call
     * again. True when it joins.
     */
    @Synchronized
    fun answer(app: Context, call: RelaySignal.Call, phoneKey: ByteArray, token: String, computerName: String): Boolean {
        val existing = joins[call.from]?.takeIf { !it.done }
        if (existing != null && !existing.reachedPeer) return false
        LinkPeers.ensureLoaded(app)
        val paired = LinkPeers.peers.value.any { it.publicKey == call.from }
        if (call.pair) {
            if (!Link.relayPairingCalled(call.from, computerName)) return false
        } else if (!paired) {
            return false
        }
        // The computer calls only when it has no session, so one still here is already dead.
        existing?.close()
        val computerKey = LinkWire.unhex(call.from)
        val request = Request.Builder()
            .url("$baseUrl/v1/connect?room=${LinkWire.relayRoom(phoneKey, computerKey)}&role=phone&region=${call.region}")
            .header("Authorization", "Bearer $token")
            .build()
        val join = Join(app, call.from, computerKey)
        joins[call.from] = join
        join.socket = open(request, join)
        timer.schedule({ if (!join.reachedPeer) join.cancel() }, PEER_WAIT_MS, TimeUnit.MILLISECONDS)
        return true
    }

    /** A new network: rooms still waiting for `peer` will not get it on the old one. */
    @Synchronized
    fun dropWaiting() {
        joins.values.filter { !it.reachedPeer }.forEach { it.cancel() }
        joins.values.removeAll { !it.reachedPeer }
    }

    /** Computers off or signed out: every room, sessions included, closes. */
    @Synchronized
    fun closeAll() {
        joins.values.forEach { it.close() }
        joins.clear()
    }

    @Synchronized
    private fun ended(join: Join) {
        joins.remove(join.computer, join)
    }

    /**
     * One WebSocket in a room, from its open to its close. Becomes the
     * [RelayPipe] of a [LinkConnection] on `peer`; that connection closing
     * closes it, and the relay closes it when the computer leaves.
     */
    private inner class Join(private val app: Context, val computer: String, private val computerKey: ByteArray) :
        WebSocketListener(), RelayPipe.Socket {
        @Volatile var socket: WebSocket? = null
        @Volatile var reachedPeer = false
            private set
        @Volatile var done = false
            private set
        @Volatile private var pipe: RelayPipe? = null
        private val finished = AtomicBoolean(false)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val type = runCatching { JSONObject(text).optString("t") }.getOrNull()
            when {
                type == "peer" && pipe == null -> {
                    reachedPeer = true
                    val relayPipe = RelayPipe(this, computerKey)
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
            if (!finished.compareAndSet(false, true)) return
            done = true
            pipe?.onClosed()
            ended(this)
            if (unauthorized) {
                // The relay no longer takes the token: signed out, as a 401 anywhere means.
                LinkRelayAuth.signOut(app)
            }
        }

        override fun send(bytes: ByteArray, offset: Int, length: Int): Boolean =
            socket?.send(bytes.toByteString(offset, length)) ?: false

        override fun send(text: String): Boolean = socket?.send(text) ?: false

        /** Done with it: the relay hears a normal close. */
        override fun close() {
            socket?.close(1000, null)
        }

        /** On a network that is gone, or no `peer` in time: no close handshake to wait for. */
        fun cancel() {
            socket?.cancel()
        }
    }

    companion object {
        /** A room with no `peer` this long after the call is left. */
        const val PEER_WAIT_MS = 15_000L
    }
}
