package com.vkpdeveloper.ftw.link.adb

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Pairs with Wireless debugging's "Pair device with pairing code", as `adb pair`
 * does (adb's pairing_connection.cpp): TLS 1.3, then SPAKE2 on the code plus
 * the TLS session's exported key, then each side's key sent encrypted. After
 * this, the phone's adb trusts [key] like a paired computer.
 *
 * [exportKeyingMaterial] comes from the platform (android.net.ssl.SSLSockets on
 * Android 12 and later), passed in so this file stays plain Java.
 */
class AdbPairing(
    private val key: AdbKeyMaterial,
    private val exportKeyingMaterial: (SSLSocket, String, Int) -> ByteArray,
) {
    /** Pairs with the pairing service at [host]:[port] using the six-digit [code]; returns the phone's adb GUID. */
    fun pair(host: String, port: Int, code: String, timeoutMs: Int = 15_000): String {
        val raw = Socket()
        val tls = try {
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            raw.soTimeout = timeoutMs
            raw.tcpNoDelay = true
            AdbTls.context(key).socketFactory.createSocket(raw, host, port, true) as SSLSocket
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
        tls.use { socket ->
            socket.useClientMode = true
            socket.startHandshake()
            val exported = exportKeyingMaterial(socket, EXPORT_LABEL, EXPORT_SIZE)
            val password = code.toByteArray(Charsets.UTF_8) + exported
            val spake = Spake2(true, CLIENT_NAME, SERVER_NAME)
            val ours = spake.generateMessage(password)
            val out = socket.outputStream
            val input = DataInputStream(socket.inputStream)
            writePacket(out, SPAKE2_MSG, ours)
            val theirs = readPacket(input, SPAKE2_MSG)
            val cipher = PairingCipher(spake.processMessage(theirs))
            val info = ByteArray(PEER_INFO_SIZE)
            info[0] = RSA_PUB_KEY
            val pub = key.adbPublicKey.toByteArray(Charsets.UTF_8)
            if (pub.size > PEER_INFO_SIZE - 2) throw IOException("Key too long")
            System.arraycopy(pub, 0, info, 1, pub.size)
            writePacket(out, PEER_INFO, cipher.encrypt(info))
            val reply = try {
                cipher.decrypt(readPacket(input, PEER_INFO))
            } catch (e: javax.crypto.AEADBadTagException) {
                throw WrongCode()
            }
            if (reply.size != PEER_INFO_SIZE || reply[0] != DEVICE_GUID) throw IOException("The phone answered with something other than its ID")
            return String(reply, 1, PEER_INFO_SIZE - 1, Charsets.UTF_8).substringBefore('\u0000')
        }
    }

    /** The code didn't match the one Wireless debugging shows. */
    class WrongCode : IOException("The pairing code didn't match")

    private fun writePacket(out: java.io.OutputStream, type: Byte, payload: ByteArray) {
        val header = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).put(VERSION).put(type).putInt(payload.size)
        out.write(header.array())
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: DataInputStream, type: Byte): ByteArray {
        val version = input.readByte()
        val got = input.readByte()
        val size = input.readInt()
        if (version != VERSION) throw IOException("Unknown pairing version $version")
        if (got != type) {
            // The phone closes on a wrong code before answering; a different packet means something else went wrong.
            throw IOException("Unexpected pairing packet $got")
        }
        if (size <= 0 || size > MAX_PAYLOAD) throw IOException("Pairing packet too big")
        return ByteArray(size).also { input.readFully(it) }
    }

    /** AES-128-GCM keyed from SPAKE2's key by HKDF-SHA256, with a counter nonce each way (adb's aes_128_gcm.cpp). */
    class PairingCipher(keyMaterial: ByteArray) {
        private val key = SecretKeySpec(hkdf(keyMaterial, HKDF_INFO.toByteArray(Charsets.US_ASCII), 16), "AES")
        private var encrypted = 0L
        private var decrypted = 0L

        fun encrypt(plain: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(encrypted++)))
            doFinal(plain)
        }

        fun decrypt(sealed: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(decrypted++)))
            doFinal(sealed)
        }

        private fun nonce(counter: Long) = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(counter).array()

        companion object {
            /** HKDF-SHA256 with no salt (RFC 5869). */
            fun hkdf(ikm: ByteArray, info: ByteArray, size: Int): ByteArray {
                val prk = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(ByteArray(32), "HmacSHA256")); doFinal(ikm) }
                val out = java.io.ByteArrayOutputStream()
                var block = ByteArray(0)
                var counter = 1
                while (out.size() < size) {
                    block = Mac.getInstance("HmacSHA256").run {
                        init(SecretKeySpec(prk, "HmacSHA256"))
                        update(block); update(info); update(counter.toByte())
                        doFinal()
                    }
                    out.write(block)
                    counter++
                }
                return out.toByteArray().copyOf(size)
            }
        }
    }

    companion object {
        const val EXPORT_LABEL = "adb-label\u0000"
        const val EXPORT_SIZE = 64
        private const val VERSION: Byte = 1
        private const val SPAKE2_MSG: Byte = 0
        private const val PEER_INFO: Byte = 1
        private const val RSA_PUB_KEY: Byte = 0
        private const val DEVICE_GUID: Byte = 1
        const val PEER_INFO_SIZE = 8192
        private const val MAX_PAYLOAD = PEER_INFO_SIZE * 2
        private const val HKDF_INFO = "adb pairing_auth aes-128-gcm key"
        private val CLIENT_NAME = "adb pair client\u0000".toByteArray(Charsets.US_ASCII)
        private val SERVER_NAME = "adb pair server\u0000".toByteArray(Charsets.US_ASCII)
    }
}

/** TLS for adb: our key and certificate for the phone, and any certificate from the phone, as adb itself does. */
object AdbTls {
    fun context(key: AdbKeyMaterial): SSLContext = SSLContext.getInstance("TLSv1.3").apply {
        init(arrayOf(key.keyManager()), arrayOf<TrustManager>(TRUST_ANY), SecureRandom())
    }

    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private val TRUST_ANY = object : X509TrustManager {
        // adb's own client trusts the phone's self-signed certificate the same way; it's our own phone on 127.0.0.1,
        // and pairing is protected by the code (SPAKE2), not by the certificate.
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
