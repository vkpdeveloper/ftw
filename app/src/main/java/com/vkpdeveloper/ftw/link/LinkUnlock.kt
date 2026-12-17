package com.vkpdeveloper.ftw.link

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONObject
import java.util.Arrays

/**
 * The phone's side of unlocking a computer and approving its sudo
 * (docs/companion-protocol-unlock.md). Both are off for every computer until
 * the owner turns them on in Settings > Computers > (a computer).
 *
 * Unlock: at setup the computer seals its login password with a random key
 * K and gives K to the phone ([setup]), which keeps it sealed by the
 * Keystore. When someone is at the locked computer and this phone is close
 * by, the computer asks ([ask]) with a fresh nonce; the phone answers with
 * K and a Keystore signature over the nonce, the computer's fingerprint and
 * the time, only over USB or the same Wi-Fi, only while it is unlocked and
 * was unlocked by hand lately, and in Ask on phone first only after a
 * fingerprint. The computer types the password; the phone never sees it.
 *
 * Login keychain: the same sealed password, with a separate fingerprint
 * approval for each keychain lock, even when screen unlock is quiet.
 *
 * sudo: pam_calmos on the computer sends the exact command; the phone shows
 * it and signs it with the biometric-bound key ([sudo]). The module checks
 * that signature itself, so the computer app is only a courier.
 *
 * Admin prompts (macOS): the CalmOSAuth plugin asks when System Settings or
 * an installer wants an administrator. The phone shows the app and the
 * right, signs them after a fingerprint, and answers with K so the computer
 * can open its sealed password for the plugin ([auth]). It rides Unlock this
 * computer, since K is kept only for computers where that is on.
 */
object LinkUnlock {
    const val UNLOCK_FEATURE = "unlock"
    const val KEYCHAIN_FEATURE = "loginKeychain"
    const val SUDO_FEATURE = "sudo"
    const val UNLOCK_ACCESS = "unlock"
    const val SUDO_ACCESS = "sudo"
    /** Event: how an unlock went, so a failure shows on the phone. */
    const val RESULT = "unlock.result"
    const val UNLOCK_CONTEXT = "calmos-unlock-v1"
    const val SUDO_CONTEXT = "calmos-sudo-v1"
    const val AUTH_CONTEXT = "calmos-auth-v1"

    val REQUESTS = setOf("unlock.setup", "unlock.ping", "unlock.ask", "unlock.auth", "unlock.keychain", "unlock.forget", "sudo.key", "sudo.ask")

    private const val FILE = "link_unlock"
    private const val K_BYTES = 32
    /** pam_calmos gives up after 20 s; the phone stops asking a moment before. */
    const val SUDO_ASK_MS = 19_000L
    const val UNLOCK_ASK_MS = 20_000L
    private const val MAX_FIELD = 1024

    fun unlockAvailable(context: Context): Boolean = RecentUnlock.secure(context)

    fun sudoAvailable(context: Context): Boolean = LinkApprovals.available(context)

    suspend fun handle(context: Context, connection: LinkConnection, type: String, m: JSONObject): JSONObject = when (type) {
        "unlock.ping" -> JSONObject()
        "unlock.setup" -> setup(context, connection, m)
        "unlock.ask" -> ask(context, connection, m)
        "unlock.auth" -> auth(context, connection, m)
        "unlock.keychain" -> keychain(context, connection, m)
        "unlock.forget" -> JSONObject().also { forget(context, connection.fingerprint) }
        "sudo.key" -> {
            if (!sudoAvailable(context)) throw LinkError.unsupported("Set up a fingerprint on the phone first")
            JSONObject().put("key", ApproveKeys.publicKey(context, ApproveKeys.APPROVE))
        }
        "sudo.ask" -> sudo(context, connection, m)
        else -> throw LinkError.unsupported()
    }

    /** `unlock.result`: a failed unlock is said on the phone, since nothing retries it. */
    fun result(context: Context, connection: LinkConnection, m: JSONObject) {
        if (m.optBoolean("ok")) return
        val why = m.optString("reason").take(200).ifBlank { "Type your password on the computer this time." }
        LinkApprovals.notice(context, "Couldn't unlock ${connection.peerName.ifBlank { "your computer" }}", why)
    }

    private fun setup(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        if (!unlockAvailable(context)) throw LinkError.unsupported("Set a screen lock on the phone first")
        val k = decode(m.optString("k")) ?: throw LinkError.failed("No key to keep")
        if (k.size != K_BYTES) throw LinkError.failed("The key is the wrong size")
        try {
            file(context).edit { putString(connection.fingerprint, Base64.encodeToString(ApproveKeys.wrap(k), Base64.NO_WRAP)) }
        } finally {
            Arrays.fill(k, 0)
        }
        return JSONObject()
            .put("unlockKey", ApproveKeys.publicKey(context, ApproveKeys.UNLOCK))
            .apply { if (sudoAvailable(context)) put("approveKey", ApproveKeys.publicKey(context, ApproveKeys.APPROVE)) }
    }

    private suspend fun ask(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        // Unlocking needs the phone near: over Tailscale or the relay it could be anywhere.
        if (!localPath(connection.path)) {
            throw LinkError.denied("Unlocking works over USB or the same Wi-Fi only")
        }
        if (!unlockAvailable(context)) throw LinkError.denied("Set a screen lock on the phone first")
        val nonce = m.optString("nonce")
        if (!validNonce(nonce)) throw LinkError.failed("No nonce")
        val t = m.optLong("t")
        val sealed = file(context).getString(connection.fingerprint, null)?.let(::decode)
            ?: throw LinkError.notFound("Set up Unlock with phone on the computer again")
        val payload = unlockPayload(nonce, connection.fingerprint, t)
        val askFirst = m.optBoolean("askFirst")
        val signature = if (askFirst) {
            val name = connection.peerName.ifBlank { "your computer" }
            LinkApprovals.sign(context, "Unlock $name?", "Touch the sensor to unlock $name.", payload, UNLOCK_ASK_MS)
                ?: throw LinkError.denied("Not approved on the phone")
        } else {
            if (!RecentUnlock.recent(context)) throw LinkError.denied("Unlock the phone first")
            ApproveKeys.signQuietly(context, payload)
        }
        val k = ApproveKeys.unwrap(sealed)
        try {
            return JSONObject()
                .put("sig", Base64.encodeToString(signature, Base64.NO_WRAP))
                .put("key", if (askFirst) "approve" else "unlock")
                .put("k", Base64.encodeToString(k, Base64.NO_WRAP))
        } finally {
            Arrays.fill(k, 0)
        }
    }

    private suspend fun sudo(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        val nonce = m.optString("nonce")
        val user = m.optString("user")
        val host = m.optString("host")
        val command = m.optString("command")
        if (!validNonce(nonce) || user.isBlank() || listOf(user, host, command).any { it.length > MAX_FIELD }) {
            throw LinkError.failed("Not a sudo request")
        }
        val name = connection.peerName.ifBlank { host.ifBlank { "your computer" } }
        val text = "$user on $host wants to run:\n$command"
        val signature = LinkApprovals.sign(context, "Run as admin on $name?", text, sudoPayload(nonce, user, host, command), SUDO_ASK_MS)
            ?: throw LinkError.denied("Not approved on the phone")
        return JSONObject().put("sig", Base64.encodeToString(signature, Base64.NO_WRAP))
    }

    private suspend fun auth(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        if (!sudoAvailable(context)) throw LinkError.unsupported("Set up a fingerprint on the phone first")
        val nonce = m.optString("nonce")
        val user = m.optString("user")
        val host = m.optString("host")
        val right = m.optString("right")
        val client = m.optString("client")
        if (!validNonce(nonce) || user.isBlank() || !validRight(right) || listOf(user, host, client).any { it.length > MAX_FIELD || it.contains('\n') }) {
            throw LinkError.failed("Not an admin prompt")
        }
        val name = connection.peerName.ifBlank { host.ifBlank { "your computer" } }
        val text = "${asker(client)} wants to change system settings as $user.\n$right"
        return approvedKey(context, connection, "Allow admin change on $name?", text, authPayload(nonce, user, host, right, client), SUDO_ASK_MS)
    }

    fun localPath(path: LinkWire.Path): Boolean = path == LinkWire.Path.USB || path == LinkWire.Path.WIFI

    private suspend fun keychain(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        if (!localPath(connection.path)) {
            throw LinkError.denied("Unlocking works over USB or the same Wi-Fi only")
        }
        val nonce = m.optString("nonce")
        if (!validNonce(nonce)) throw LinkError.failed("No nonce")
        val name = connection.peerName.ifBlank { "your Mac" }
        return approvedKey(
            context, connection, "Unlock the login keychain on $name?",
            "Apps with access can use their saved passwords.",
            keychainPayload(nonce, connection.fingerprint), UNLOCK_ASK_MS,
        )
    }

    fun keychainPayload(nonce: String, computer: String): ByteArray =
        "calmos-keychain-v1\n$nonce\n$computer".toByteArray(Charsets.UTF_8)

    /** Always require a fresh biometric, even if screen unlock is set to quiet. */
    private suspend fun approvedKey(
        context: Context, connection: LinkConnection, title: String, text: String, payload: ByteArray, timeout: Long,
    ): JSONObject {
        val prefs = file(context)
        val sealed = prefs.getString(connection.fingerprint, null)
            ?: throw LinkError.notFound("Set up Unlock with phone on the computer again")
        val signature = LinkApprovals.sign(context, title, text, payload, timeout)
            ?: throw LinkError.denied("Not approved on the phone")
        // Revoking access, unpairing or setting up again while the prompt was open invalidates it.
        if (prefs.getString(connection.fingerprint, null) != sealed) throw LinkError.denied("Unlock setup changed")
        val k = ApproveKeys.unwrap(decode(sealed) ?: throw LinkError.failed("Invalid unlock key"))
        try {
            return JSONObject()
                .put("sig", Base64.encodeToString(signature, Base64.NO_WRAP))
                .put("k", Base64.encodeToString(k, Base64.NO_WRAP))
        } finally {
            Arrays.fill(k, 0)
        }
    }

    /** An authorization right's name, as macOS writes them: system.preferences.sharing. */
    fun validRight(right: String): Boolean = right.length in 1..200 && right.all { (it.isLetterOrDigit() && it.code < 128) || it in "._-" }

    /** The app asking, by name: "System Settings" from its path. */
    fun asker(client: String): String {
        Regex("([^/]+)\\.app(?:/|$)").find(client)?.let { return it.groupValues[1] }
        return client.split('/').lastOrNull { it.isNotBlank() }?.takeIf { it != "?" } ?: "An app"
    }

    /** The bytes signed for one of macOS's administrator prompts, exactly as the CalmOSAuth plugin builds them (calmos_core.c). */
    fun authPayload(nonce: String, user: String, host: String, right: String, client: String): ByteArray =
        listOf(AUTH_CONTEXT, nonce, user, host, right, client).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** The bytes signed for an unlock, as the computer rebuilds them to check. */
    fun unlockPayload(nonce: String, computer: String, t: Long): ByteArray =
        listOf(UNLOCK_CONTEXT, nonce, computer, t.toString()).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** The bytes signed for sudo, exactly as pam_calmos builds them (calmos_core.c). */
    fun sudoPayload(nonce: String, user: String, host: String, command: String): ByteArray =
        listOf(SUDO_CONTEXT, nonce, user, host, command).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** Base64 of 16 to 64 random bytes. */
    fun validNonce(nonce: String): Boolean {
        if (nonce.length > 100) return false
        val size = decode(nonce)?.size ?: return false
        return size in 16..64
    }

    private fun decode(text: String): ByteArray? = runCatching { Base64.decode(text, Base64.NO_WRAP) }.getOrNull()?.takeIf { text.isNotEmpty() }

    fun isSetUp(context: Context, fingerprint: String): Boolean = file(context).contains(fingerprint)

    /** The computer was unpaired or asked to forget: K goes, so its sealed password opens no more. */
    fun forget(context: Context, fingerprint: String) {
        file(context).edit { remove(fingerprint) }
    }

    fun clear(context: Context) {
        file(context).edit { clear() }
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
