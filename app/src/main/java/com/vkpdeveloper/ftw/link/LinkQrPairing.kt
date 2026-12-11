package com.vkpdeveloper.ftw.link

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What a computer's pairing QR code holds:
 * `calmos://pair?v=1&k=<key>&s=<secret>&n=<name>&p=<platform>`, where `k`
 * is the computer's static public key and `s` a one-time secret, both
 * base64url without padding.
 */
data class LinkQrCode(val publicKey: ByteArray, val secret: ByteArray, val name: String, val platform: String) {
    override fun equals(other: Any?): Boolean =
        other is LinkQrCode && publicKey.contentEquals(other.publicKey) && secret.contentEquals(other.secret)

    override fun hashCode(): Int = publicKey.contentHashCode()

    companion object {
        /** The scanned text, or null when it is not a CalmOS pairing code. */
        fun parse(text: String?): LinkQrCode? {
            val uri = runCatching { Uri.parse(text?.trim() ?: return null) }.getOrNull() ?: return null
            if (uri.scheme != "calmos" || uri.host != "pair") return null
            if (uri.getQueryParameter("v") != "1") return null
            val key = decode(uri.getQueryParameter("k")) ?: return null
            val secret = decode(uri.getQueryParameter("s")) ?: return null
            if (key.size != 32 || secret.size < 16) return null
            return LinkQrCode(
                publicKey = key,
                secret = secret,
                name = uri.getQueryParameter("n").orEmpty().take(80).ifBlank { "Computer" },
                platform = uri.getQueryParameter("p").orEmpty().take(20),
            )
        }

        private fun decode(text: String?): ByteArray? =
            text?.let { runCatching { Base64.decode(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }.getOrNull() }
    }
}

/** Where a QR pairing stands, for the Pair a computer page. */
sealed interface LinkQrState {
    data object Idle : LinkQrState
    /** Scanned; waiting for that computer to reach the phone. Once it has, [Link]'s offer shows the code. */
    data class Waiting(val name: String) : LinkQrState
    data class Paired(val name: String) : LinkQrState
}

/**
 * Pairing by QR code (docs/companion-protocol.md, "QR pairing"). Scanning
 * the computer's code opens the pairing window for that one computer: only
 * the key in the code may pair, because the phone read the key straight off
 * the computer's screen. The phone proves it scanned the code by sending an
 * HMAC of its own static key under the code's secret in handshake message 2,
 * so the computer knows it reached a phone that scanned. Someone else could
 * have scanned it too, so the person confirms on the computer, comparing the
 * 6-digit code both screens show; the computer's pair.ok stores it here
 * ([Link.computerConfirmed]).
 */
object LinkQrPairing {
    private const val PROOF_LABEL = "calmos-qr-phone"

    @Volatile private var expected: LinkQrCode? = null
    private val mutable = MutableStateFlow<LinkQrState>(LinkQrState.Idle)
    val state: StateFlow<LinkQrState> = mutable

    /** The person scanned [code]: pairing opens for that computer alone. */
    fun start(code: LinkQrCode) {
        Link.openPairing()
        expected = code
        mutable.value = LinkQrState.Waiting(code.name)
    }

    /** Pairing closed (page left, Cancel, timeout or done). Keeps a finished result for the page. */
    fun clear() {
        expected = null
        if (mutable.value is LinkQrState.Waiting) mutable.value = LinkQrState.Idle
    }

    fun reset() {
        expected = null
        mutable.value = LinkQrState.Idle
    }

    val active: Boolean get() = expected != null

    /** Whether [remoteStatic] is the computer whose code was scanned. */
    fun matches(remoteStatic: ByteArray): Boolean = expected?.publicKey?.contentEquals(remoteStatic) == true

    /** The proof for handshake message 2, while a scanned code waits. */
    fun proof(context: Context): String? {
        val code = expected ?: return null
        return proof(code.secret, LinkKeys.staticKey(context).public)
    }

    fun proof(secret: ByteArray, phonePublicKey: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        mac.update(PROOF_LABEL.toByteArray(Charsets.US_ASCII))
        return LinkWire.hex(mac.doFinal(phonePublicKey))
    }

    /** The scanned computer was confirmed on it and is stored. */
    internal fun paired(name: String) {
        expected = null
        mutable.value = LinkQrState.Paired(name)
    }
}
