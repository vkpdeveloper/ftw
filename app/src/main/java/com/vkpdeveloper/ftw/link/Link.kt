package com.vkpdeveloper.ftw.link

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFont
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * A computer asking to pair, with the code both screens show. [byQr]: it
 * reached the phone through a scanned QR code, so the person confirms on the
 * computer, not here.
 */
data class LinkPairingOffer(val name: String, val platform: String, val code: String, val byQr: Boolean = false)

data class LinkUiState(
    val listening: Boolean = false,
    /** Fingerprint of each connected computer and how it reached the phone. */
    val connected: Map<String, LinkWire.Path> = emptyMap(),
    /** Set while the Pair a computer screen is open. */
    val pairingUntil: Long? = null,
    val offer: LinkPairingOffer? = null,
)

/**
 * The phone side of Computers (docs/companion-protocol.md). While the switch
 * in Settings > Computers is on, the phone listens on [LinkWire.PORT] and
 * advertises itself with NSD; computers dial in. Signed in to the relay, it
 * also waits there for computers it has no session with ([LinkRelay]). Each
 * connection is a [LinkConnection]; this object holds them, fans phone events
 * out to the ready ones, and keeps [LinkService] running while at least one is.
 *
 * Everything lives in the launcher's own process, which Android rarely
 * kills because it is the home app with a bound notification listener.
 */
object Link {
    private const val TAG = "Link"
    private const val PAIRING_WINDOW_MS = 2 * 60_000L
    private const val CHECK_EVERY_S = 20L
    /** For a computer that pings every 10 or 20 s; one that lists [LinkKeepAlive.FEATURE] gets longer. */
    internal const val SILENT_LIMIT_MS = LinkKeepAlive.LIMIT_MS

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timer = Executors.newSingleThreadScheduledExecutor()

    private val mutable = MutableStateFlow(LinkUiState())
    val state: StateFlow<LinkUiState> = mutable

    private val connections = CopyOnWriteArrayList<LinkConnection>()
    @Volatile private var server: ServerSocket? = null
    @Volatile private var nsdListener: NsdManager.RegistrationListener? = null
    @Volatile private var pending: LinkConnection? = null
    private var pairingTimeout: ScheduledFuture<*>? = null
    private var pinger: ScheduledFuture<*>? = null
    @Volatile private lateinit var app: Context

    /** Set by the first [sync], which runs before any computer can connect. */
    internal val context: Context get() = app

    /**
     * Matches Settings > Computers: listens or stops with the switch, and
     * tells connected computers when a feature switch changed. Call after any
     * change there. Safe to call often.
     */
    fun sync(context: Context) {
        app = context.applicationContext
        // The first start makes the key in the Keystore, which is slow for the main thread.
        if (Prefs(app).companionEnabled) scope.launch { start() } else stop()
        LinkRelay.sync(app)
        LinkWatchers.onSwitchesChanged(app)
        LinkProximity.sync(app)
        // Unlock with phone answers only after the phone was unlocked by hand lately.
        if (Prefs(app).companionEnabled) RecentUnlock.watch(app)
    }

    val readyConnections: List<LinkConnection> get() = connections.filter { it.ready && !it.closed }

    val hasReady: Boolean get() = connections.any { it.ready && !it.closed }

    /** A file, photo, screen share or camera is moving between this phone and a computer. */
    val streaming: Boolean get() = connections.any { !it.closed && it.streaming }

    @Synchronized
    private fun start() {
        if (server != null) return
        val socket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(LinkWire.PORT))
            }
        }.getOrElse {
            Log.w(TAG, "Could not listen on ${LinkWire.PORT}", it)
            return
        }
        server = socket
        mutable.update { it.copy(listening = true) }
        Thread({ acceptLoop(socket) }, "link-accept").apply { isDaemon = true }.start()
        register()
        pinger = timer.scheduleWithFixedDelay(::dropSilent, CHECK_EVERY_S, CHECK_EVERY_S, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun stop() {
        val socket = server ?: return
        server = null
        runCatching { socket.close() }
        unregister()
        pinger?.cancel(false)
        pinger = null
        connections.forEach { it.close() }
        // Computers is off: no share waits for a computer to come back.
        ScreenMirror.stop(app)
        closePairing()
        mutable.update { it.copy(listening = false, connected = emptyMap()) }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            adopt(TcpPipe(client))
        }
    }

    /** Runs a new connection on [pipe]: an accepted socket, or a relay room the computer just joined. */
    internal fun adopt(pipe: LinkPipe) {
        val connection = LinkConnection(app, pipe)
        connections += connection
        Thread({ connection.run() }, "link-${connection.address}").apply { isDaemon = true }.start()
    }

    private fun register() {
        val nsd = app.getSystemService(NsdManager::class.java) ?: return
        val info = NsdServiceInfo().apply {
            serviceName = phoneName(app)
            serviceType = LinkWire.SERVICE_TYPE
            port = LinkWire.PORT
            setAttribute("id", LinkKeys.fingerprint(app))
            setAttribute("name", phoneName(app))
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w(TAG, "NSD registration failed: $error")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { nsdListener = listener }
            .onFailure { Log.w(TAG, "NSD registration failed", it) }
    }

    private fun unregister() {
        val listener = nsdListener ?: return
        nsdListener = null
        runCatching { app.getSystemService(NsdManager::class.java)?.unregisterService(listener) }
    }

    /**
     * Computers ping every 10 s (every 20 s before), or an idle link every 60
     * to 120 s when both list [LinkKeepAlive.FEATURE], and the phone answers
     * each, so the phone sends no pings of its own: it only drops a
     * connection that went quiet for longer than its computer pings.
     */
    private fun dropSilent() {
        val now = System.currentTimeMillis()
        connections.forEach { connection ->
            if (isSilent(connection.lastReceivedAt, now, connection.remoteFeatures)) connection.close()
        }
    }

    internal fun isSilent(lastReceivedAt: Long, now: Long, remoteFeatures: Set<String> = emptySet()): Boolean =
        LinkKeepAlive.isSilent(lastReceivedAt, now, remoteFeatures)

    // ── pairing ──────────────────────────────────────────────────────────────

    fun isPairingOpen(): Boolean = mutable.value.pairingUntil?.let { it > System.currentTimeMillis() } == true

    /** How long the pairing window stays open, so the computer can count down with it. */
    fun pairingLeftMs(): Long = mutable.value.pairingUntil?.let { (it - System.currentTimeMillis()).coerceAtLeast(0) } ?: 0

    /** The Pair a computer screen opened. Closes itself after two minutes. */
    @Synchronized
    fun openPairing() {
        pairingTimeout?.cancel(false)
        val until = System.currentTimeMillis() + PAIRING_WINDOW_MS
        mutable.update { it.copy(pairingUntil = until, offer = null) }
        pairingTimeout = timer.schedule({ closePairing() }, PAIRING_WINDOW_MS, TimeUnit.MILLISECONDS)
    }

    /** The screen closed, Cancel was tapped or the window ran out. */
    @Synchronized
    fun closePairing() {
        pairingTimeout?.cancel(false)
        pairingTimeout = null
        pending?.let { if (!it.ready) it.rejectPairing() }
        pending = null
        LinkQrPairing.clear()
        mutable.update { it.copy(pairingUntil = null, offer = null) }
    }

    /** One offer at a time; a second computer is turned away until the first is settled. */
    @Synchronized
    internal fun offerPairing(connection: LinkConnection): Boolean {
        if (!isPairingOpen() || pending != null) return false
        val code = connection.pairingCode ?: return false
        pending = connection
        mutable.update { it.copy(offer = LinkPairingOffer(connection.peerName, connection.platform, code, connection.byQr)) }
        return true
    }

    /** The person tapped Pair. A QR pairing is confirmed on the computer instead ([computerConfirmed]). */
    @Synchronized
    fun acceptPairing() {
        val connection = pending?.takeIf { !it.byQr } ?: return
        pending = null
        connection.acceptPairing()
        pairingTimeout?.cancel(false)
        mutable.update { it.copy(pairingUntil = null, offer = null) }
    }

    /** By QR: the person clicked Pair on the computer, which sent pair.ok. Only now is the computer stored. */
    @Synchronized
    internal fun computerConfirmed(connection: LinkConnection) {
        if (pending !== connection || !connection.byQr || !isPairingOpen()) return
        pending = null
        connection.acceptPairing()
        pairingTimeout?.cancel(false)
        LinkQrPairing.paired(connection.peerName)
        mutable.update { it.copy(pairingUntil = null, offer = null) }
    }

    @Synchronized
    internal fun onPairingCancelled(connection: LinkConnection) {
        if (pending !== connection) return
        pending = null
        // The computer spent its QR code on this try; the person scans its new one.
        if (connection.byQr) LinkQrPairing.clear()
        mutable.update { it.copy(offer = null) }
    }

    /** Forgets [fingerprint]; a connected computer is told and dropped. */
    fun unpair(context: Context, fingerprint: String) {
        connections.filter { it.fingerprint == fingerprint }.forEach {
            it.send(JSONObject().put("t", "unpair"))
            ScreenMirror.stopFor(context, it)
            it.close()
        }
        LinkPeers.remove(context, fingerprint)
        LinkRelay.sync(context)
        Analytics.computerUnpaired(byPhone = true)
    }

    // ── sessions ─────────────────────────────────────────────────────────────

    internal fun onSessionStarted(connection: LinkConnection) {
        mutable.update { it.copy(connected = it.connected + (connection.fingerprint to connection.path)) }
        ScreenMirror.onSessionStarted(app, connection)
        connection.send(hello())
        connection.send(appearance(app))
        LinkWatchers.onSessionStarted(app, connection)
        LinkService.update(app)
        // An idle relay listener for this computer is no longer needed.
        LinkRelay.sync(app)
    }

    internal fun onClosed(connection: LinkConnection) {
        connections.remove(connection)
        if (pending === connection) onPairingCancelled(connection)
        val stillThere = connections.filter { it.ready && !it.closed }
        mutable.update { state -> state.copy(connected = stillThere.associate { it.fingerprint to it.path }) }
        if (connection.ready) {
            // A share whose computer can take it back is held for a moment instead of stopped.
            ScreenMirror.onConnectionClosed(app, connection)
            LinkCamera.stopFor(app, connection)
            PhoneMic.stopFor(connection)
            PhoneHeadset.stopFor(connection)
            LinkAgent.onConnectionClosed(app, connection)
            LinkChats.onSessionEnded(connection.fingerprint)
            LinkWatchers.onSessionEnded(app, stillThere.isEmpty())
            LinkService.update(app)
            // With no session left, this computer can reach the phone through the relay again.
            LinkRelay.sync(app)
        }
    }

    /** Sends [message] to every ready computer. */
    fun broadcast(message: JSONObject) {
        val text = message.toString()
        readyConnections.forEach { it.send(JSONObject(text)) }
    }

    /** Re-sends hello so computers learn a feature changed (a switch, a permission, Share anonymous usage). */
    fun featuresChanged() {
        if (!hasReady) return
        broadcast(hello())
    }

    /** Sends hello to one computer, after its access changed. */
    internal fun helloTo(connection: LinkConnection) = connection.send(hello())

    private fun hello(): JSONObject {
        val (share, id) = Analytics.companionUsage()
        return JSONObject()
            .put("t", "hello")
            .put("v", 1)
            .put("app", BuildConfig.VERSION_NAME)
            .put("features", JSONArray(LinkFeatures.current(app)))
            // The computer sends usage stats as this phone's id, or nothing at all while share is false.
            .put("usage", JSONObject().put("share", share).apply { if (id != null) put("id", id) })
            // Where the phone is on its Wi-Fi, so a computer on the same one moves off Tailscale (PhoneLan).
            .put(PhoneLan.HELLO_FIELD, JSONArray(PhoneLan.wifiAddresses(app)))
            // The relay account, so a computer signed in with another Google account can say so.
            .apply { LinkRelayAuth.accountId(app)?.let { put("relay", it) } }
    }

    fun appearance(context: Context): JSONObject {
        val prefs = Prefs(context)
        // Home, the drawer and Settings always draw dark (FtwTheme(darkTheme = true)),
        // so the computer matches that with the bright side of the ink.
        val argb = FtwInk.fromId(prefs.appInk).bright.toArgb()
        return JSONObject()
            .put("t", "appearance")
            .put("theme", "dark")
            .put("ink", "#%06X".format(argb and 0xFFFFFF))
            .put("font", FtwFont.fromId(prefs.appFont).id)
    }

    fun phoneName(context: Context): String {
        val named = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        } else null
        return named?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }
}
