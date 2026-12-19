package com.vkpdeveloper.ftw.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.link.adb.AdbClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * `dev.install` (Dev Mode, full build): an agent's APK streams into CalmOS's
 * cache and goes in without a tap from the person, the first way that works:
 *
 * 1. The debugging lane ([DevShell]), when it is up: `pm install` as the
 *    shell, with CalmOS as the installer of record and permissions granted if asked.
 * 2. Android's installer with no confirmation asked (Android 12+): Android
 *    allows it for an update to an app CalmOS installed before.
 * 3. Android's installer with its Install screen, which [DevAutoConfirm]
 *    presses for CalmOS, as the person asked Dev Mode to do. Play Protect's
 *    questions and "allow installs from CalmOS" stay with the person.
 *
 * The computer asks `dev.result` with the install's token until it is known.
 * An offer with `person: true` is one the person started on the computer, by
 * dropping an APK on its phone screen window ([DevMode.DROP_FEATURE]).
 */
object DevInstall {
    private const val TAG = "DevInstall"
    private const val DIR = "dev-installs"
    /** After this long on Android's Install screen with nothing pressed, the person is asked. */
    private const val CONFIRM_MS = 45_000L
    private const val KEEP = 20
    private const val ENDED = "The install was stopped: the person pressed Stop or turned Dev Mode off"
    /**
     * A person's install has no agent session to end, but it still needs AI agents
     * on for the computer that sent it: turning that off stops it, as for an agent's.
     */
    private fun byPerson(context: Context, fingerprint: String): () -> Boolean {
        val access = LinkPermissions.all.first { it.key == LinkAgent.ACCESS }
        return { LinkPermissions.isOn(context, fingerprint, access) }
    }

    class Result(val token: String) {
        @Volatile var state: String = "receiving"
        @Volatile var pkg: String = ""
        @Volatile var label: String = ""
        @Volatile var versionName: String = ""
        @Volatile var versionCode: Long = 0
        @Volatile var how: String = ""
        @Volatile var message: String = ""
        /** When Android's Install screen came up, in uptime. */
        @Volatile var confirmSince: Long = 0

        fun json(): JSONObject = JSONObject()
            .put("token", token)
            .put("state", state)
            .put("pkg", pkg)
            .put("label", label)
            .put("versionName", versionName)
            .put("versionCode", versionCode)
            .put("how", how)
            .put("message", message)

        val done: Boolean get() = state == "installed" || state == "failed" || state == "person"
    }

    private val results = ConcurrentHashMap<String, Result>()
    private val order = ArrayDeque<String>()

    private fun track(token: String): Result = synchronized(order) {
        val result = Result(token)
        results[token] = result
        order.addLast(token)
        while (order.size > KEEP) order.removeFirstOrNull()?.let { results.remove(it) }
        result
    }

    internal fun byToken(token: String): Result? = results[token]

    /** How [token]'s install went, waiting up to [waitMs] for it to be known. */
    suspend fun result(token: String, waitMs: Long): JSONObject {
        val result = results[token] ?: throw LinkError.notFound("No install with that token")
        val until = SystemClock.uptimeMillis() + waitMs
        while (!result.done && SystemClock.uptimeMillis() < until) {
            // Android's Install screen still up after a while: something on it is the person's (Play Protect, a setting).
            if (result.confirmSince > 0 && SystemClock.uptimeMillis() - result.confirmSince > CONFIRM_MS) {
                result.state = "person"
                result.message = "Android's Install screen for ${result.label.ifBlank { result.pkg }} waits on the phone with a question CalmOS leaves to them"
                break
            }
            delay(250)
        }
        return result.json()
    }

    fun receive(context: Context, connection: LinkConnection, offer: JSONObject): LinkStreamSink? {
        val stream = offer.optInt("stream")
        fun refuse(why: String): LinkStreamSink? {
            Log.i(TAG, why)
            connection.send(JSONObject().put("t", "stream.cancel").put("stream", stream))
            return null
        }
        if (!BuildConfig.PHONE_SYNC_FULL || !DevMode.enabled(context)) return refuse("Dev Mode is off")
        val agent = AgentRules.name(offer.optString("agent"))
        // An agent's install belongs to the session that sent it: Stop ends it, even if the agent starts a new session
        // meanwhile. One the person started on the computer (an APK dropped on its phone screen window) has no agent
        // behind it, so no session to end; Dev Mode going off still does. Both need AI agents on for that computer.
        val session: () -> Boolean = if (offer.optBoolean("person")) byPerson(context.applicationContext, connection.fingerprint) else LinkAgent.bound(connection, agent) ?: return refuse("No agent session")
        val token = offer.optString("token").takeIf { it.matches(Regex("^[0-9a-f]{8,64}$")) } ?: return refuse("No token")
        val size = offer.optLong("size")
        if (size <= 0 || size > AgentInstall.MAX_BYTES) return refuse("Too big")
        val grant = offer.optBoolean("grant")
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val file = File(dir, "$token-${AgentInstall.safeName(offer.optString("name"))}")
        val output = runCatching { file.outputStream().buffered() }.getOrElse { return refuse("Could not write") }
        val digest = MessageDigest.getInstance("SHA-256")
        val result = track(token)
        var received = 0L
        var stopped = false
        return object : LinkStreamSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                received += length
                if (received > AgentInstall.MAX_BYTES) error("Too big")
                // Stop (or Dev Mode going off) ends the transfer here, not only once the file is in.
                if (!DevMode.enabled(context) || !session()) {
                    stopped = true
                    error(ENDED)
                }
                digest.update(bytes, offset, length)
                output.write(bytes, offset, length)
            }

            override fun end(sha256: String?) {
                runCatching { output.close() }
                if (sha256 != null && !sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)) {
                    file.delete()
                    fail(result, "The APK arrived damaged; send it again")
                    return
                }
                // The install goes on only while the agent that sent it may act: Stop or
                // Dev Mode going off before Android commits it ends it here.
                val allowed = { DevMode.enabled(context) && session() }
                if (!allowed()) {
                    file.delete()
                    fail(result, ENDED)
                    return
                }
                result.state = "installing"
                Link.scope.launch(Dispatchers.IO) {
                    runCatching { install(context.applicationContext, file, result, grant, allowed) }.onFailure {
                        Log.w(TAG, "Install failed", it)
                        fail(result, it.message ?: "Could not start the install")
                        file.delete()
                    }
                }
            }

            override fun cancel() {
                runCatching { output.close() }
                file.delete()
                fail(result, if (stopped) ENDED else "The APK didn't arrive whole")
            }
        }
    }

    private fun fail(result: Result, why: String) {
        result.message = why
        result.state = "failed"
        DevAutoConfirm.done(result.token)
    }

    private fun install(context: Context, file: File, result: Result, grant: Boolean, allowed: () -> Boolean) {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(file.path, 0) ?: return fail(result, "That file isn't an app Android can read").also { file.delete() }
        archive.applicationInfo?.let {
            it.sourceDir = file.path
            it.publicSourceDir = file.path
        }
        result.pkg = archive.packageName
        result.label = archive.applicationInfo?.loadLabel(pm)?.toString().orEmpty()
        result.versionName = archive.versionName.orEmpty()
        result.versionCode = DevMode.versionCode(archive)
        if (archive.packageName == context.packageName) return fail(result, "Dev Mode doesn't install CalmOS itself; update it from Settings > Updates").also { file.delete() }
        // The app joins the test apps only once Android has installed it, so an APK
        // that reuses another app's name (and fails its signature check) adds nothing.

        if (!allowed()) return fail(result, ENDED).also { file.delete() }
        // 1. The debugging lane.
        val shell = try {
            DevShell.install(context, file, grant, allowed)
        } catch (e: AdbClient.Stopped) {
            file.delete()
            return fail(result, ENDED)
        }
        if (shell != null) {
            file.delete()
            if (shell.contains("Success")) {
                DevMode.addTestApp(context, archive.packageName)
                result.how = "shell"
                result.state = "installed"
            } else {
                fail(result, shell.lines().lastOrNull { it.isNotBlank() }?.trim()?.take(300) ?: "pm install failed")
            }
            return
        }

        // 2 and 3. Android's installer.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pm.canRequestPackageInstalls()) {
            file.delete()
            result.message = "Android doesn't let CalmOS install apps yet. On the phone: Settings > Apps > Special app access > Install unknown apps > CalmOS > Allow, once. Or turn on Dev Mode's debugging lane"
            result.state = "person"
            return
        }
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(archive.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite(file.name, 0, file.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                if (!allowed()) {
                    installer.abandonSession(id)
                    return fail(result, ENDED)
                }
                DevAutoConfirm.arm(archive.packageName, result.label, result.token, allowed)
                session.commit(DevInstallReceiver.pendingIntent(context, id, result.token).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        } finally {
            file.delete()
        }
    }

    /** Android's installer said how a session went. */
    internal fun onStatus(context: Context, token: String, status: Int, message: String, confirm: Intent?) {
        val result = results[token] ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // A first install, or an update Android wants confirmed: its Install screen, pressed by DevAutoConfirm.
                result.confirmSince = SystemClock.uptimeMillis()
                result.how = "confirmed"
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (confirm != null) runCatching { context.startActivity(confirm) }.onFailure { Log.i(TAG, "Install screen didn't open", it) }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                if (result.pkg.isNotEmpty()) DevMode.addTestApp(context, result.pkg)
                if (result.how.isEmpty()) result.how = "silent"
                result.state = "installed"
                DevAutoConfirm.done(token)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                result.message = message.ifBlank { "The install was cancelled on the phone" }
                result.state = "person"
                DevAutoConfirm.done(token)
            }
            else -> fail(result, message.ifBlank { "Android refused it (status $status)" })
        }
    }
}

/** Android's installer reports on a Dev Mode install session here. */
class DevInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra(EXTRA_TOKEN) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        DevInstall.onStatus(context.applicationContext, token, status, message, confirm)
    }

    companion object {
        private const val EXTRA_TOKEN = "token"

        /** Explicit, to this receiver only. Mutable because the installer adds its status to it. */
        fun pendingIntent(context: Context, sessionId: Int, token: String): PendingIntent {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(context, DevInstallReceiver::class.java)
                .setPackage(context.packageName)
                .putExtra(EXTRA_TOKEN, token)
            return PendingIntent.getBroadcast(context, sessionId, intent, flags)
        }
    }
}
