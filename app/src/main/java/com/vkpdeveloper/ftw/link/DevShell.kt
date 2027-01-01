package com.vkpdeveloper.ftw.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.ssl.SSLSockets
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.adb.AdbClient
import com.vkpdeveloper.ftw.link.adb.AdbKey
import com.vkpdeveloper.ftw.link.adb.AdbPairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Dev Mode's debugging lane (Settings > Labs > Dev Mode): CalmOS's own adb
 * client ([AdbClient]) on the phone's Wireless debugging, the way a computer
 * would use it, so it works the same over the relay, Wi-Fi and Tailscale. With
 * it, installs need no tap at all (`cmd package install`), and agents can read
 * logcat and run the shell commands [DevShellPolicy] allows on test apps.
 *
 * The person pairs it once, with Wireless debugging's code
 * ([DevShellPairing]). Then CalmOS grants itself WRITE_SECURE_SETTINGS through
 * the lane and uses it for one setting only: turning Wireless debugging back
 * on when Android turns it off (after a restart or a new Wi-Fi). Wireless
 * debugging needs Wi-Fi, and pairing needs Android 12 or later.
 */
object DevShell {
    private const val TAG = "DevShell"
    const val CONNECT_TYPE = "_adb-tls-connect._tcp"
    const val PAIRING_TYPE = "_adb-tls-pairing._tcp"
    private const val LOCALHOST = "127.0.0.1"
    private const val FIND_MS = 4_000L
    private const val WAKE_MS = 3_000L
    private const val PROBE_MS = 5_000L
    private const val GRANT_MS = 10_000L
    private const val MIN_RUN_MS = 1_000L
    private const val MAX_OUT = 200_000
    private const val INSTALL_MS = 5 * 60_000
    private const val ADB_WIFI = "adb_wifi_enabled"

    @Volatile private var port = 0
    @Volatile private var lastError: String? = null

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun enabled(context: Context): Boolean = DevMode.enabled(context) && Prefs(context).devShell

    /** Where the lane stands, and what the person or agent can do about it. */
    fun state(context: Context): Pair<String, String> {
        val prefs = Prefs(context)
        return when {
            !DevMode.enabled(context) || !prefs.devShell -> "off" to "The debugging lane is off (Settings > Labs > Dev Mode). Installs and testing work without it."
            !supported() -> "unsupported" to "The debugging lane needs Android 12 or later."
            !prefs.devShellPaired || !AdbKey.exists(context) -> "unpaired" to "The debugging lane isn't paired (Settings > Labs > Dev Mode). Installs and testing work without it."
            port > 0 && lastError == null -> "connected" to "Connected to Wireless debugging."
            else -> "paired" to (lastError ?: "Paired; it connects when Wireless debugging is on, which needs Wi-Fi.")
        }
    }

    /** Dev Mode or the lane was switched; connects in the background when it is on. */
    fun settingChanged(context: Context) {
        if (!enabled(context)) {
            generation++
            port = 0
            lastError = null
            DevShellPairing.cancel(context)
            return
        }
        if (supported() && Prefs(context).devShellPaired && AdbKey.exists(context)) Link.scope.launch(Dispatchers.IO) { runCatching { client(context) } }
    }

    /**
     * Runs one allowed command for `dev.shell`, while [allowed] (the agent still
     * has its session; Stop ends it) holds: it is checked again once the lane is
     * found and the connection is up, just before the command goes, and Stop
     * while the command runs closes its connection.
     */
    suspend fun command(context: Context, argv: List<String>, timeoutMs: Long, allowed: () -> Boolean = { true }): JSONObject {
        DevShellPolicy.check(argv, Prefs(context).devApps)?.let { throw LinkError.denied(it) }
        return run(context, argv, timeoutMs, allowed)
    }

    /** Whether the lane can be tried now: on, paired and on Android 12+ (it may still be out of reach, off Wi-Fi). */
    fun usable(context: Context): Boolean = state(context).first.let { it == "connected" || it == "paired" }

    /**
     * Runs a command CalmOS itself builds, not an agent's, so [DevShellPolicy]
     * doesn't apply; the caller keeps it to test apps. The test display's
     * launches and keys ([DevDisplay]) go this way.
     */
    internal suspend fun own(context: Context, argv: List<String>, timeoutMs: Long, allowed: () -> Boolean = { true }): JSONObject =
        run(context, argv, timeoutMs, allowed)

    /**
     * Puts back a test switch ([DevSwitches]): policy-checked like an agent's command, with [also] counting as test
     * apps (an app whose language CalmOS changed, since removed from them), and run even when Dev Mode or the lane
     * was just turned off, so turning them off can put the phone back. It needs the lane still paired.
     */
    internal suspend fun restoring(context: Context, argv: List<String>, timeoutMs: Long, also: Set<String> = emptySet()): JSONObject {
        DevShellPolicy.check(argv, Prefs(context).devApps + also)?.let { throw LinkError.denied(it) }
        return run(context, argv, timeoutMs, { true }, needOn = false)
    }

    /** Whether the lane is paired and could connect, whether or not Dev Mode and the lane are on. */
    fun paired(context: Context): Boolean = supported() && Prefs(context).devShellPaired && AdbKey.exists(context)

    private suspend fun run(context: Context, argv: List<String>, timeoutMs: Long, allowed: () -> Boolean, needOn: Boolean = true): JSONObject {
        val (state, why) = state(context)
        if (needOn && (state == "off" || state == "unsupported" || state == "unpaired")) throw LinkError.denied(why)
        if (!needOn && !paired(context)) throw LinkError.failed(DevSwitches.RECONNECT)
        return withContext(Dispatchers.IO) {
            // One budget for the request: finding the lane comes out of the command's time.
            // Discovery stops a second before the end, so the command itself keeps at least that.
            val end = SystemClock.elapsedRealtime() + timeoutMs
            val line = DevShellPolicy.shellLine(argv)
            val still = { allowed() && (!needOn || DevMode.enabled(context)) }
            fun outOfReach() = LinkError.failed(if (needOn) state(context).second else DevSwitches.RECONNECT)
            val known = port
            val out = try {
                val direct = runOnKnownPort(context, known, line, end, still)
                if (direct != null) {
                    direct
                } else {
                    val client = client(context, end - MIN_RUN_MS, failed = known)
                    val left = end - SystemClock.elapsedRealtime()
                    if (left < MIN_RUN_MS) throw LinkError.failed("Finding the debugging lane took the request's whole time; try again")
                    if (client == null) throw outOfReach()
                    if (!still()) throw LinkError.denied(LinkAgent.STOPPED)
                    client.run(line, left.toInt(), maxBytes = MAX_OUT, allowed = still)
                }
            } catch (e: AdbClient.Stopped) {
                throw LinkError.denied(LinkAgent.STOPPED)
            } catch (e: AdbClient.NotPaired) {
                lostPairing(context)
                throw outOfReach()
            } catch (e: java.io.IOException) {
                // Wireless debugging dropped mid-command: the lane is gone, which callers (Restore) tell apart from a refusal.
                throw LinkError.failed("The debugging lane dropped: ${e.message ?: "connection lost"}")
            }
            // An app the lane uninstalled stops being a test app, so a later app with its name doesn't inherit the grant.
            DevShellPolicy.uninstalled(argv)?.let { pkg -> if (out.code == 0 && !DevMode.isInstalled(context, pkg)) DevMode.removeTestApp(context, pkg) }
            JSONObject().put("out", out.text).put("code", out.code ?: JSONObject.NULL).put("cut", out.cut)
        }
    }

    /**
     * Runs [line] on [known], the port that last answered, by [end] (SystemClock.elapsedRealtime). Null when there is
     * no such port or connecting to it failed; once the command was sent its failure is thrown, so it never runs twice.
     */
    private fun runOnKnownPort(context: Context, known: Int, line: String, end: Long, allowed: () -> Boolean): AdbClient.Output? {
        if (known <= 0) return null
        fun left() = end - SystemClock.elapsedRealtime()
        val client = AdbClient(AdbKey.get(context), LOCALHOST, known)
        val out = try {
            client.run(line, left().toInt(), maxBytes = MAX_OUT, connectMs = PROBE_MS.toInt(), allowed = allowed)
        } catch (_: AdbClient.NoConnection) {
            return null
        }
        // Not when the lane was turned off or forgotten while the command ran.
        if (port == known) {
            lastError = null
            selfGrant(context, client, left())
        }
        return out
    }

    /**
     * Installs [file] through the lane; null when the lane isn't up, so the caller uses Android's installer. Blocking.
     * Throws [AdbClient.Stopped] when [allowed] stops holding, before or while the file goes.
     */
    fun install(context: Context, file: File, grant: Boolean, allowed: () -> Boolean = { true }): String? {
        if (!enabled(context) || !supported() || !Prefs(context).devShellPaired || !AdbKey.exists(context)) return null
        val client = runCatching { client(context) }.getOrNull() ?: return null
        val line = buildList {
            addAll(listOf("cmd", "package", "install", "-S", file.length().toString(), "-r", "-t"))
            if (grant) add("-g")
            addAll(listOf("-i", context.packageName))
        }
        return try {
            file.inputStream().use { client.run(DevShellPolicy.shellLine(line), INSTALL_MS, stdin = it, stdinSize = file.length(), allowed = allowed).text.trim() }
        } catch (e: AdbClient.Stopped) {
            throw e
        } catch (e: AdbClient.NotPaired) {
            lostPairing(context)
            null
        } catch (e: Exception) {
            Log.w(TAG, "Install through the lane failed", e)
            lastError = "The debugging lane dropped: ${e.message}"
            null
        }
    }

    /**
     * A client on Wireless debugging's current port, turning it on first when CalmOS may; null when it can't be
     * reached. Every probe, wait and grant stops by [until] (SystemClock.elapsedRealtime); running out of time
     * leaves the last known port and error as they were. [failed] is a port that just didn't connect, so it is skipped.
     */
    private fun client(context: Context, until: Long = Long.MAX_VALUE, failed: Int = 0): AdbClient? {
        if (!supported()) return null
        val key = AdbKey.get(context)
        val tried = mutableSetOf(failed)
        fun left() = until - SystemClock.elapsedRealtime()
        fun attempt(p: Int): AdbClient? {
            if (p <= 0 || left() <= 0 || !tried.add(p)) return null
            val client = AdbClient(key, LOCALHOST, p)
            return try {
                val out = client.run("echo ok", minOf(PROBE_MS, left()).toInt().coerceAtLeast(1), maxBytes = 100)
                if (out.text.trim() != "ok") return null
                port = p
                lastError = null
                selfGrant(context, client, left())
                client
            } catch (e: AdbClient.NotPaired) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        try {
            attempt(port)?.let { return it }
            if (left() > 0) for (p in find(context, CONNECT_TYPE, minOf(FIND_MS, left()))) attempt(p)?.let { return it }
            if (left() > 0 && wakeWirelessDebugging(context, left())) {
                if (left() > 0) for (p in find(context, CONNECT_TYPE, minOf(FIND_MS + WAKE_MS, left()))) attempt(p)?.let { return it }
            }
        } catch (e: AdbClient.NotPaired) {
            lostPairing(context)
            return null
        }
        if (left() <= 0) return null
        port = 0
        lastError = if (canWriteSecure(context)) {
            "Wireless debugging didn't answer. It needs Wi-Fi; on mobile data the lane waits."
        } else {
            "Wireless debugging is off. The person can turn it on in Developer options; CalmOS keeps it on once it connected once."
        }
        return null
    }

    private fun lostPairing(context: Context) {
        Prefs(context).devShellPaired = false
        port = 0
        lastError = "Wireless debugging no longer knows CalmOS. Pair the lane again in Settings > Labs > Dev Mode."
    }

    private fun canWriteSecure(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Turns Wireless debugging on, when CalmOS was allowed to (its own grant through the lane). */
    private fun wakeWirelessDebugging(context: Context, leftMs: Long = WAKE_MS): Boolean {
        if (!canWriteSecure(context)) return false
        val on = runCatching { Settings.Global.getInt(context.contentResolver, ADB_WIFI, 0) == 1 }.getOrDefault(false)
        if (on) return false
        return runCatching { Settings.Global.putInt(context.contentResolver, ADB_WIFI, 1) }.getOrDefault(false).also {
            if (it) Thread.sleep(minOf(WAKE_MS, leftMs).coerceAtLeast(0L))
        }
    }

    /** Once connected: let CalmOS turn Wireless debugging back on by itself later. */
    private fun selfGrant(context: Context, client: AdbClient, leftMs: Long = GRANT_MS) {
        // Skipped when the request has too little time left; the next connection grants it.
        if (canWriteSecure(context) || leftMs < MIN_RUN_MS) return
        runCatching { client.run(DevShellPolicy.shellLine(listOf("pm", "grant", context.packageName, Manifest.permission.WRITE_SECURE_SETTINGS)), minOf(GRANT_MS, leftMs).toInt()) }
            .onFailure { Log.w(TAG, "Couldn't grant WRITE_SECURE_SETTINGS", it) }
    }

    /** Pairs with the code the person typed; the pairing service's port comes from [find]. */
    @RequiresApi(Build.VERSION_CODES.S)
    fun pair(context: Context, code: String): Result<Unit> = runCatching {
        val started = generation
        val ports = find(context, PAIRING_TYPE, FIND_MS * 2)
        if (ports.isEmpty()) error("Couldn't find the pairing screen. Keep Wireless debugging's \"Pair device with pairing code\" open and try again.")
        val key = AdbKey.get(context)
        val pairing = AdbPairing(key) { socket, label, size -> SSLSockets.exportKeyingMaterial(socket, label, null, size) ?: error("The pairing connection gave no keying material") }
        var last: Exception? = null
        for (p in ports) {
            try {
                pairing.pair(LOCALHOST, p, code.trim())
                // Turned off or forgotten while pairing: this attempt no longer counts.
                if (started != generation || !enabled(context)) throw Abandoned()
                Prefs(context).devShellPaired = true
                lastError = null
                Link.scope.launch(Dispatchers.IO) { runCatching { client(context) } }
                return@runCatching
            } catch (e: Abandoned) {
                throw e
            } catch (e: AdbPairing.WrongCode) {
                throw IllegalStateException("That code didn't match. Check the code on the pairing screen and try again.")
            } catch (e: Exception) {
                last = e
            }
        }
        throw IllegalStateException("Pairing didn't finish: ${last?.message ?: "no answer"}")
    }

    /** Forgets the pairing; the person can remove "calmos@phone" from Wireless debugging's paired devices too. */
    fun unpair(context: Context): Boolean {
        generation++
        Prefs(context).devShellPaired = false
        port = 0
        val gone = AdbKey.forget(context)
        lastError = if (gone) null else "CalmOS couldn't delete its debugging key. Press Forget again."
        return gone
    }

    /** A pairing that the lane being turned off or forgotten overtook. */
    class Abandoned : IllegalStateException("The debugging lane was turned off before pairing finished.")

    /** Bumped when the lane is turned off or forgotten, so pairing work started before then is dropped. */
    @Volatile private var generation = 0

    /** Ports this phone advertises for [type], found with Android's network service discovery. Blocking. */
    @Suppress("DEPRECATION")
    fun find(context: Context, type: String, timeoutMs: Long): List<Int> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val own = ownAddresses()
        val found = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val pending = java.util.concurrent.LinkedBlockingQueue<NsdServiceInfo>()
        val stopped = CountDownLatch(1)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = stopped.countDown()
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = stopped.countDown()
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = stopped.countDown()
            override fun onServiceFound(info: NsdServiceInfo) { pending.add(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { return emptyList() }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        fun left() = deadline - SystemClock.elapsedRealtime()
        try {
            while (left() > 0) {
                val info = pending.poll(left().coerceIn(1L, 200L), TimeUnit.MILLISECONDS) ?: continue
                // Resolve one at a time; older Androids refuse overlapping resolves.
                val done = CountDownLatch(1)
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done.countDown()
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = serviceInfo.host?.hostAddress?.substringBefore('%')
                        // Other phones on the network advertise Wireless debugging too; only ours counts.
                        if (host != null && (host in own || serviceInfo.host.isLoopbackAddress) && serviceInfo.port !in found) found += serviceInfo.port
                        done.countDown()
                    }
                })
                done.await(left().coerceIn(1L, 2_000L), TimeUnit.MILLISECONDS)
                if (found.isNotEmpty() && pending.isEmpty()) break
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
            // Waits at most what's left (a little, at least, so the listener lets go).
            stopped.await(left().coerceIn(50L, 1_000L), TimeUnit.MILLISECONDS)
        }
        return found.toList()
    }

    private fun ownAddresses(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress?.substringBefore('%') }.toSet()
    }.getOrDefault(emptySet())
}
