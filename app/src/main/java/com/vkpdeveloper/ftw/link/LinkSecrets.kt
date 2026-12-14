package com.vkpdeveloper.ftw.link

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONObject
import java.util.Arrays

/**
 * The phone's side of approving a computer's secrets and SSH sign-ins
 * (docs/companion-protocol-unlock.md, `secrets` and `ssh`). Off for every
 * computer until the owner turns on "Passwords and SSH keys" for it in
 * Settings > Computers > (a computer).
 *
 * Secrets: the computer seals each secret (a Git password, an API token for a
 * script, a keychain's password) under its own random key K and gives K to
 * the phone ([seal]), which keeps it sealed by the Keystore. To use the
 * secret, the computer asks ([ask]); the phone names the secret and who
 * wants it, and hands K back only after a fingerprint, with a signature by
 * [ApproveKeys.APPROVE] over the request so the computer knows it was this
 * phone.
 *
 * SSH: [ApproveKeys.SSH] is a P-256 key that never leaves the Keystore. The
 * computer's SSH agent offers it to ssh, and each sign-in is signed here
 * after a fingerprint ([sshSign]).
 */
object LinkSecrets {
    const val ACCESS = "secrets"
    const val SECRETS_FEATURE = "secrets"
    const val SSH_FEATURE = "ssh"
    const val SECRET_CONTEXT = "calmos-secret-v1"

    val REQUESTS = setOf("secret.key", "secret.seal", "secret.ask", "secret.forget", "ssh.key", "ssh.sign")

    private const val FILE = "link_secrets"
    private const val K_BYTES = 32
    private const val MAX_ID = 64
    private const val MAX_LABEL = 200
    /** An SSH sign-in's data is a session id, a user name and a public key: well under this. */
    private const val MAX_SSH_DATA = 8192
    const val ASK_MS = 30_000L

    fun available(context: Context): Boolean = LinkApprovals.available(context)

    suspend fun handle(context: Context, connection: LinkConnection, type: String, m: JSONObject): JSONObject {
        if (!available(context)) throw LinkError.unsupported("Set up a fingerprint on the phone first")
        return when (type) {
            "secret.key" -> JSONObject().put("key", ApproveKeys.publicKey(context, ApproveKeys.APPROVE))
            "secret.seal" -> seal(context, connection, m)
            "secret.ask" -> ask(context, connection, m)
            "secret.forget" -> JSONObject().also { forgetOne(context, connection.fingerprint, m.optString("id")) }
            "ssh.key" -> JSONObject().put("key", ApproveKeys.publicKey(context, ApproveKeys.SSH))
            "ssh.sign" -> sshSign(context, connection, m)
            else -> throw LinkError.unsupported()
        }
    }

    private fun seal(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        val id = m.optString("id")
        if (!validId(id)) throw LinkError.failed("Not a secret")
        val k = decode(m.optString("k")) ?: throw LinkError.failed("No key to keep")
        if (k.size != K_BYTES) throw LinkError.failed("The key is the wrong size")
        try {
            file(context).edit { putString(entry(connection.fingerprint, id), Base64.encodeToString(ApproveKeys.wrap(k), Base64.NO_WRAP)) }
        } finally {
            Arrays.fill(k, 0)
        }
        return JSONObject()
    }

    private suspend fun ask(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        val id = m.optString("id")
        val nonce = m.optString("nonce")
        val label = m.optString("label").take(MAX_LABEL).ifBlank { "a saved password" }
        val who = m.optString("who").take(MAX_LABEL)
        if (!validId(id) || !LinkUnlock.validNonce(nonce)) throw LinkError.failed("Not a secret request")
        val sealed = file(context).getString(entry(connection.fingerprint, id), null)?.let(::decode)
            ?: throw LinkError.notFound("This phone doesn't hold that secret. Save it again on the computer.")
        val name = connection.peerName.ifBlank { "your computer" }
        val text = if (who.isBlank()) "Use $label on $name." else "$who on $name wants $label."
        val signature = LinkApprovals.sign(context, "Use $label?", text, secretPayload(nonce, connection.fingerprint, id), ASK_MS)
            ?: throw LinkError.denied("Not approved on the phone")
        val k = ApproveKeys.unwrap(sealed)
        try {
            return JSONObject()
                .put("sig", Base64.encodeToString(signature, Base64.NO_WRAP))
                .put("k", Base64.encodeToString(k, Base64.NO_WRAP))
        } finally {
            Arrays.fill(k, 0)
        }
    }

    private suspend fun sshSign(context: Context, connection: LinkConnection, m: JSONObject): JSONObject {
        val data = decode(m.optString("data")) ?: throw LinkError.failed("Nothing to sign")
        if (data.isEmpty() || data.size > MAX_SSH_DATA) throw LinkError.failed("Not an SSH sign-in")
        val user = m.optString("user").take(MAX_LABEL)
        val name = connection.peerName.ifBlank { "your computer" }
        val text = if (user.isBlank()) "ssh on $name wants to sign in with your phone's key." else "ssh on $name wants to sign in as $user with your phone's key."
        val signature = LinkApprovals.sign(context, "Use your SSH key?", text, data, ASK_MS, ApproveKeys.SSH)
            ?: throw LinkError.denied("Not approved on the phone")
        return JSONObject().put("sig", Base64.encodeToString(signature, Base64.NO_WRAP))
    }

    /** What the phone signs when it hands over a secret's key: the nonce, the computer and the secret. */
    fun secretPayload(nonce: String, computer: String, id: String): ByteArray =
        listOf(SECRET_CONTEXT, nonce, computer, id).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** The computer's own id for a secret: letters, digits, - and _ only, so it never carries the secret's name. */
    fun validId(id: String): Boolean = id.length in 8..MAX_ID && id.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' }

    private fun entry(fingerprint: String, id: String) = "$fingerprint|$id"

    private fun decode(text: String): ByteArray? =
        if (text.isEmpty()) null else runCatching { Base64.decode(text, Base64.NO_WRAP) }.getOrNull()

    fun holds(context: Context, fingerprint: String, id: String): Boolean = file(context).contains(entry(fingerprint, id))

    private fun forgetOne(context: Context, fingerprint: String, id: String) {
        if (validId(id)) file(context).edit { remove(entry(fingerprint, id)) }
    }

    /** The computer was unpaired or its switch turned off: every key it gave goes, so none of its secrets open. */
    fun forget(context: Context, fingerprint: String) {
        val prefs = file(context)
        val gone = prefs.all.keys.filter { it.startsWith("$fingerprint|") }
        if (gone.isNotEmpty()) prefs.edit { gone.forEach(::remove) }
    }

    fun clear(context: Context) {
        file(context).edit { clear() }
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
