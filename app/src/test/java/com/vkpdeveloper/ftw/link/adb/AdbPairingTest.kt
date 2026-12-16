package com.vkpdeveloper.ftw.link.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class AdbPairingTest {
    /** The exported TLS key both sides would get; the JVM has no API for it, so the test fixes it. */
    private val exported = ByteArray(64) { (it * 3).toByte() }

    /** Plays Wireless debugging's pairing service with [code]; returns the key the client sent. */
    private fun fakePairing(server: ServerSocket, code: String, sentKey: StringBuilder) = thread {
        server.accept().use { raw ->
            val tls = AdbFakes.server(AdbFakes.key(), mutableListOf<X509Certificate>()).socketFactory.createSocket(raw, "127.0.0.1", raw.port, true) as SSLSocket
            tls.useClientMode = false
            tls.startHandshake()
            val input = DataInputStream(tls.inputStream)
            val out = DataOutputStream(tls.outputStream)
            val bob = Spake2(false, "adb pair server\u0000".toByteArray(), "adb pair client\u0000".toByteArray())
            val ours = bob.generateMessage(code.toByteArray() + exported)
            fun read(type: Int): ByteArray {
                check(input.readByte().toInt() == 1)
                check(input.readByte().toInt() == type)
                return ByteArray(input.readInt()).also { input.readFully(it) }
            }
            fun write(type: Int, payload: ByteArray) {
                out.writeByte(1); out.writeByte(type); out.writeInt(payload.size); out.write(payload); out.flush()
            }
            val theirs = read(0)
            write(0, ours)
            val cipher = AdbPairing.PairingCipher(bob.processMessage(theirs))
            val info = try {
                cipher.decrypt(read(1))
            } catch (e: Exception) {
                // A wrong code: adbd just closes.
                return@use
            }
            sentKey.append(String(info, 1, info.size - 1).substringBefore('\u0000'))
            val guid = ByteArray(AdbPairing.PEER_INFO_SIZE)
            guid[0] = 1
            "adb-FAKE123".toByteArray().copyInto(guid, 1)
            write(1, cipher.encrypt(guid))
        }
    }

    @Test
    fun `pairs with the right code and sends our adb key`() {
        val key = AdbFakes.key()
        val sent = StringBuilder()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val phone = fakePairing(server, "482913", sent)
            val guid = AdbPairing(key) { _, label, size ->
                check(label == "adb-label\u0000" && size == 64)
                exported
            }.pair("127.0.0.1", server.localPort, "482913")
            phone.join(5_000)
            assertEquals("adb-FAKE123", guid)
            assertEquals(key.adbPublicKey, sent.toString())
        }
    }

    @Test
    fun `a wrong code fails`() {
        val sent = StringBuilder()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val phone = fakePairing(server, "111111", sent)
            val error = runCatching { AdbPairing(AdbFakes.key()) { _, _, _ -> exported }.pair("127.0.0.1", server.localPort, "222222", 5_000) }.exceptionOrNull()
            phone.join(5_000)
            assertTrue(error is java.io.IOException)
            assertEquals("", sent.toString())
        }
    }

    @Test
    fun `hkdf matches RFC 5869's first SHA-256 case without salt`() {
        // RFC 5869 test case 3: IKM = 22 x 0x0b, no salt, no info, L = 42.
        val okm = AdbPairing.PairingCipher.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), 42)
        assertEquals("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8", okm.joinToString("") { "%02x".format(it) })
    }
}
