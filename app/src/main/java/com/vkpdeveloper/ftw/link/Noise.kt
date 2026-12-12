package com.vkpdeveloper.ftw.link

import com.google.crypto.tink.subtle.X25519
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** An X25519 key pair as raw 32-byte values. */
class NoiseKeyPair(val private: ByteArray, val public: ByteArray) {
    companion object {
        fun generate(): NoiseKeyPair = fromPrivate(X25519.generatePrivateKey())

        fun fromPrivate(private: ByteArray): NoiseKeyPair = NoiseKeyPair(private, X25519.publicFromPrivate(private))
    }
}

class NoiseException(message: String) : Exception(message)

/**
 * One direction of a Noise transport, or the handshake's cipher while keyed.
 * AES-256-GCM with the nonce Noise specifies for AESGCM: 4 zero bytes then
 * the 8-byte big-endian counter.
 */
class NoiseCipher internal constructor(private var key: ByteArray?) {
    var nonce: Long = 0
        private set

    val hasKey: Boolean get() = key != null

    // Reused frame to frame; each init gets the next nonce, so no IV repeats under a key.
    private var cipher: Cipher? = null
    private var keySpec: SecretKeySpec? = null
    private val iv = ByteArray(12)

    internal fun setKey(next: ByteArray) {
        key = next
        nonce = 0
        cipher = null
        keySpec = null
    }

    fun encrypt(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val k = key ?: return plaintext
        return gcm(Cipher.ENCRYPT_MODE, k, ad).doFinal(plaintext).also { advance() }
    }

    fun decrypt(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val k = key ?: return ciphertext
        val plain = try {
            gcm(Cipher.DECRYPT_MODE, k, ad).doFinal(ciphertext)
        } catch (e: java.security.GeneralSecurityException) {
            throw NoiseException("Bad message")
        }
        advance()
        return plain
    }

    private fun gcm(mode: Int, k: ByteArray, ad: ByteArray): Cipher {
        // 2^64-1 is reserved; v1 closes well before that (see the protocol doc).
        if (nonce == Long.MAX_VALUE) throw NoiseException("Nonce used up")
        for (i in 0 until 8) iv[4 + i] = (nonce ushr (56 - 8 * i)).toByte()
        val spec = keySpec ?: SecretKeySpec(k, "AES").also { keySpec = it }
        val gcm = cipher ?: Cipher.getInstance("AES/GCM/NoPadding").also { cipher = it }
        gcm.init(mode, spec, GCMParameterSpec(128, iv))
        gcm.updateAAD(ad)
        return gcm
    }

    private fun advance() {
        nonce += 1
    }
}

/**
 * `Noise_XX_25519_AESGCM_SHA256`, both roles, exactly as Noise revision 34
 * describes it:
 *
 * ```
 * -> e
 * <- e, ee, s, es
 * -> s, se
 * ```
 *
 * The desktop is always the initiator and the phone the responder. Call
 * [writeMessage] and [readMessage] in turn; after the third message
 * [isFinished] is true and [split] gives the two transport ciphers.
 * [ephemeral] is only for test vectors.
 */
class NoiseXX(
    private val initiator: Boolean,
    prologue: ByteArray,
    private val static: NoiseKeyPair,
    private val ephemeral: NoiseKeyPair? = null,
) {
    private var ck: ByteArray
    private var h: ByteArray
    private val cipher = NoiseCipher(null)
    private var e: NoiseKeyPair? = null
    private var re: ByteArray? = null
    var remoteStatic: ByteArray? = null
        private set
    private var step = 0

    init {
        val name = PROTOCOL_NAME.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= HASH_LEN) name.copyOf(HASH_LEN) else sha256(name)
        ck = h.copyOf()
        mixHash(prologue)
    }

    val isFinished: Boolean get() = step == 3

    /** The handshake hash, for channel binding (the pairing code). */
    val handshakeHash: ByteArray get() = h.copyOf()

    fun writeMessage(payload: ByteArray): ByteArray {
        check(myTurn()) { "Not this side's turn to write" }
        val out = java.io.ByteArrayOutputStream()
        when (step) {
            0 -> {
                out.write(writeEphemeral())
            }
            1 -> {
                out.write(writeEphemeral())
                mixKey(dh(e!!, re!!))
                out.write(encryptAndHash(static.public))
                mixKey(dh(static, re!!))
            }
            2 -> {
                out.write(encryptAndHash(static.public))
                mixKey(dh(static, re!!))
            }
        }
        out.write(encryptAndHash(payload))
        step += 1
        return out.toByteArray()
    }

    fun readMessage(message: ByteArray): ByteArray {
        check(!myTurn() && step < 3) { "Not this side's turn to read" }
        var at = 0
        fun take(n: Int): ByteArray {
            if (message.size < at + n) throw NoiseException("Short handshake message")
            return message.copyOfRange(at, at + n).also { at += n }
        }
        val keyedStatic = DH_LEN + TAG_LEN
        when (step) {
            0 -> {
                re = take(DH_LEN).also(::mixHash)
            }
            1 -> {
                re = take(DH_LEN).also(::mixHash)
                mixKey(dh(e!!, re!!))
                remoteStatic = decryptAndHash(take(keyedStatic))
                mixKey(dh(e!!, remoteStatic!!))
            }
            2 -> {
                remoteStatic = decryptAndHash(take(keyedStatic))
                mixKey(dh(e!!, remoteStatic!!))
            }
        }
        val payload = decryptAndHash(message.copyOfRange(at, message.size))
        step += 1
        return payload
    }

    /** (send, receive) for this side. */
    fun split(): Pair<NoiseCipher, NoiseCipher> {
        check(isFinished) { "Handshake not finished" }
        val (k1, k2) = hkdf(ck, ByteArray(0))
        val c1 = NoiseCipher(k1.copyOf(32))
        val c2 = NoiseCipher(k2.copyOf(32))
        return if (initiator) c1 to c2 else c2 to c1
    }

    private fun myTurn(): Boolean = if (initiator) step == 0 || step == 2 else step == 1

    private fun writeEphemeral(): ByteArray {
        val pair = ephemeral ?: NoiseKeyPair.generate()
        e = pair
        mixHash(pair.public)
        return pair.public
    }

    private fun dh(own: NoiseKeyPair, remote: ByteArray): ByteArray =
        try {
            X25519.computeSharedSecret(own.private, remote)
        } catch (e: java.security.InvalidKeyException) {
            throw NoiseException("Bad public key")
        }

    private fun mixHash(data: ByteArray) {
        h = sha256(h + data)
    }

    private fun mixKey(ikm: ByteArray) {
        val (nextCk, k) = hkdf(ck, ikm)
        ck = nextCk
        cipher.setKey(k.copyOf(32))
    }

    private fun encryptAndHash(plain: ByteArray): ByteArray =
        cipher.encrypt(h, plain).also(::mixHash)

    private fun decryptAndHash(data: ByteArray): ByteArray {
        val plain = cipher.decrypt(h, data)
        mixHash(data)
        return plain
    }

    companion object {
        const val PROTOCOL_NAME = "Noise_XX_25519_AESGCM_SHA256"
        private const val HASH_LEN = 32
        private const val DH_LEN = 32
        private const val TAG_LEN = 16

        fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }

        /** Noise's HKDF with two outputs. */
        private fun hkdf(chainingKey: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
            val temp = hmac(chainingKey, ikm)
            val out1 = hmac(temp, byteArrayOf(1))
            val out2 = hmac(temp, out1 + byteArrayOf(2))
            return out1 to out2
        }
    }
}
