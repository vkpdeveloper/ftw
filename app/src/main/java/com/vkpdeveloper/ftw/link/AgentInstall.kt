package com.vkpdeveloper.ftw.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.BuildConfig
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * `agent.install` (full build): an AI agent on a computer sends an app it
 * builds, so the person can install it and the agent can test it.
 *
 * The APK streams into CalmOS's cache, then goes to Android's installer as a
 * session that always asks the person. Installing stays their step: Android
 * shows its Install screen, a notification says which agent sent what, and
 * agents can't press Install themselves ([AgentRules]). Only a computer with
 * AI agents on, an agent that has a session, and control on may send one.
 */
object AgentInstall {
    const val TYPE = "agent.install"
    const val FEATURE = "agentInstall"
    private const val TAG = "AgentInstall"
    private const val DIR = "agent-installs"
    /** Larger than any app an agent is likely to build, small enough not to fill the phone. */
    const val MAX_BYTES = 1L shl 30

    fun receive(context: Context, connection: LinkConnection, offer: JSONObject): LinkStreamSink? {
        val stream = offer.optInt("stream")
        fun refuse(why: String): LinkStreamSink? {
            Log.i(TAG, why)
            connection.send(JSONObject().put("t", "stream.cancel").put("stream", stream))
            return null
        }
        if (!BuildConfig.PHONE_SYNC_FULL) return refuse("Not this build")
        val agent = AgentRules.name(offer.optString("agent"))
        if (!LinkControl.available(context) || !LinkAgent.hasSession(connection, agent)) return refuse("No agent session")
        val size = offer.optLong("size")
        if (size <= 0 || size > MAX_BYTES) return refuse("Too big")
        val name = safeName(offer.optString("name"))
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        // Only the newest app waits here; older ones were installed or turned down.
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, name)
        val output = runCatching { file.outputStream().buffered() }.getOrElse { return refuse("Could not write") }
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        return object : LinkStreamSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                received += length
                if (received > MAX_BYTES) error("Too big")
                digest.update(bytes, offset, length)
                output.write(bytes, offset, length)
            }

            override fun end(sha256: String?) {
                runCatching { output.close() }
                if (sha256 != null && !sha256.equals(LinkWire.hex(digest.digest()), ignoreCase = true)) {
                    file.delete()
                    return
                }
                runCatching { install(context, file, agent) }.onFailure {
                    Log.w(TAG, "Could not start the install", it)
                    file.delete()
                }
            }

            override fun cancel() {
                runCatching { output.close() }
                file.delete()
            }
        }
    }

    /** A plain file name that ends in .apk. */
    internal fun safeName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_')
            .take(100)
            .ifEmpty { "app" }
        return if (base.endsWith(".apk", ignoreCase = true)) base else "$base.apk"
    }

    private fun install(context: Context, file: File, agent: String) {
        // Installing is the person's step; an agent's wait_for hears when Android adds or updates the app.
        val pkg = runCatching { context.packageManager.getPackageArchiveInfo(file.path, 0)?.packageName }.getOrNull()
        AgentWait.handedOff(context, AgentHandOff.Kind.INSTALL, pkg.orEmpty(), null)
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite(file.name, 0, file.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            session.commit(AgentInstallReceiver.pendingIntent(context, id, agent, file.name).intentSender)
        }
        file.delete()
    }
}

/**
 * Android's installer reports on an agent's install session here. Its Install
 * screen is shown right away (CalmOS's accessibility service lets it come to
 * the front) and a notification opens it too, in case Android keeps it back.
 * Android shows its own result once the person answers.
 */
class AgentInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE) != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            if (message.isNotEmpty()) Log.i(TAG, "Install ended: $message")
            return
        }
        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val agent = intent.getStringExtra(EXTRA_AGENT).orEmpty().ifEmpty { "An AI agent" }
        val app = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val open = PendingIntent.getActivity(context, NOTICE_REQUEST, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        AgentNotices.handOff(context, "$agent sent an app to install", "Tap to see Android's Install screen for $app. Installing stays with you.", open, AgentWait.handOff?.takeIf { it.kind == AgentHandOff.Kind.INSTALL }?.id)
        runCatching { context.startActivity(confirm) }.onFailure { Log.i(TAG, "Install screen waits in the notification") }
    }

    companion object {
        private const val TAG = "AgentInstall"
        private const val EXTRA_AGENT = "agent"
        private const val EXTRA_NAME = "name"
        private const val NOTICE_REQUEST = 7_412

        /** Explicit, to this receiver only. Mutable because the installer adds its status to it. */
        fun pendingIntent(context: Context, sessionId: Int, agent: String, name: String): PendingIntent {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(context, AgentInstallReceiver::class.java)
                .setPackage(context.packageName)
                .putExtra(EXTRA_AGENT, agent)
                .putExtra(EXTRA_NAME, name)
            return PendingIntent.getBroadcast(context, sessionId, intent, flags)
        }
    }
}
