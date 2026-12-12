package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkWire.hex
import com.vkpdeveloper.ftw.link.LinkWire.unhex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseXXTest {

    // The one Noise_XX_25519_AESGCM_SHA256 vector in cacophony's vectors/cacophony.txt.
    private val prologue = unhex("4a6f686e2047616c74")
    private val initStatic = "e61ef9919cde45dd5f82166404bd08e38bceb5dfdfded0a34c8df7ed542214d1"
    private val initEphemeral = "893e28b9dc6ca8d611ab664754b8ceb7bac5117349a4439a6b0569da977c464a"
    private val respStatic = "4a3acbfdb163dec651dfa3194dece676d437029c62a408b4c5ea9114246e4893"
    private val respEphemeral = "bbdb4cdbd309f1a1f2e1456967fe288cadd6f712d65dc7b7793d5e63da6b375b"
    private val handshakeHash = "1b7aefb1125762aa21a252890d00af54519638b76437444538f9a52f21e2e0dc"
    private val messages = listOf(
        "4c756477696720766f6e204d69736573" to
            "ca35def5ae56cec33dc2036731ab14896bc4c75dbb07a61f879f8e3afa4c79444c756477696720766f6e204d69736573",
        "4d757272617920526f746862617264" to
            "95ebc60d2b1fa672c1f46a8aa265ef51bfe38e7ccb39ec5be34069f144808843757117acceb05bd7a45733bc22015c97a9d0cbaf41b80446d5988ff5127235d76b79eade70f473d6a4ef521fdcbeda5340d01e028ba793fc059f2724a83af05f12dda0448a7621a926b379a92477fd",
        "462e20412e20486179656b" to
            "c90f1cf77eba4e50edb038991565e36c9758943a989229b6051244dc4fbecb6946744b401af2ee1a5881b65fbb87fd07cb6a328ececc9ce6ce84c399dc332d4fd521fa4bb7f467ce909395",
        "4361726c204d656e676572" to "bc3fa77f6aca3e8466d7dc6bea10013e88a6a29add5132b461806c",
        "4a65616e2d426170746973746520536179" to "250b01074cdfe0df2ecf8ccbf1737b15a2ddb5b52fd9a396604e9c793cee3b3bb9",
        "457567656e2042f6686d20766f6e2042617765726b" to
            "449d4d433b3cdc3d02bf6fc881774b9df54366ebcffb9689bb13f14709822cd7ef42bcdb4d",
    )

    @Test
    fun matchesCacophonyVector() {
        val initiator = NoiseXX(
            initiator = true,
            prologue = prologue,
            static = NoiseKeyPair.fromPrivate(unhex(initStatic)),
            ephemeral = NoiseKeyPair.fromPrivate(unhex(initEphemeral)),
        )
        val responder = NoiseXX(
            initiator = false,
            prologue = prologue,
            static = NoiseKeyPair.fromPrivate(unhex(respStatic)),
            ephemeral = NoiseKeyPair.fromPrivate(unhex(respEphemeral)),
        )

        // Handshake: initiator, responder, initiator.
        for (i in 0 until 3) {
            val (payload, ciphertext) = messages[i]
            val (writer, reader) = if (i % 2 == 0) initiator to responder else responder to initiator
            val sent = writer.writeMessage(unhex(payload))
            assertEquals("message $i", ciphertext, hex(sent))
            assertEquals("message $i payload", payload, hex(reader.readMessage(sent)))
        }
        assertTrue(initiator.isFinished && responder.isFinished)
        assertEquals(handshakeHash, hex(initiator.handshakeHash))
        assertEquals(handshakeHash, hex(responder.handshakeHash))
        assertArrayEquals(NoiseKeyPair.fromPrivate(unhex(respStatic)).public, initiator.remoteStatic)
        assertArrayEquals(NoiseKeyPair.fromPrivate(unhex(initStatic)).public, responder.remoteStatic)

        // Transport: the vector keeps alternating, so the responder speaks next.
        val (iSend, iRecv) = initiator.split()
        val (rSend, rRecv) = responder.split()
        for (i in 3 until messages.size) {
            val (payload, ciphertext) = messages[i]
            val (send, recv) = if (i % 2 == 0) iSend to rRecv else rSend to iRecv
            val sent = send.encrypt(ByteArray(0), unhex(payload))
            assertEquals("message $i", ciphertext, hex(sent))
            assertEquals(payload, hex(recv.decrypt(ByteArray(0), sent)))
        }
    }

    @Test(expected = NoiseException::class)
    fun tamperedMessageFails() {
        val a = NoiseXX(true, prologue, NoiseKeyPair.generate())
        val b = NoiseXX(false, prologue, NoiseKeyPair.generate())
        b.readMessage(a.writeMessage(ByteArray(0)))
        val second = b.writeMessage(ByteArray(0))
        second[40] = (second[40].toInt() xor 1).toByte()
        a.readMessage(second)
    }

    @Test
    fun pairingCodeIsSixDigitsAndSameOnBothSides() {
        val a = NoiseXX(true, LinkWire.PROLOGUE.toByteArray(), NoiseKeyPair.generate())
        val b = NoiseXX(false, LinkWire.PROLOGUE.toByteArray(), NoiseKeyPair.generate())
        b.readMessage(a.writeMessage(ByteArray(0)))
        a.readMessage(b.writeMessage("{}".toByteArray()))
        b.readMessage(a.writeMessage("{}".toByteArray()))
        val code = LinkWire.pairingCode(a.handshakeHash)
        assertEquals(code, LinkWire.pairingCode(b.handshakeHash))
        assertTrue(code.matches(Regex("\\d{6}")))
    }

    @Test
    fun tailscaleAddressesAreRecognised() {
        fun path(ip: String) = LinkWire.pathOf(java.net.InetAddress.getByName(ip))
        assertEquals(LinkWire.Path.TAILSCALE, path("100.101.102.103"))
        assertEquals(LinkWire.Path.TAILSCALE, path("fd7a:115c:a1e0::1"))
        assertEquals(LinkWire.Path.WIFI, path("100.128.0.1"))
        assertEquals(LinkWire.Path.WIFI, path("192.168.1.20"))
    }

    @Test
    fun aComputerOnTheLoopbackCameOverTheUsbCable() {
        fun path(ip: String) = LinkWire.pathOf(java.net.InetAddress.getByName(ip))
        assertEquals(LinkWire.Path.USB, path("127.0.0.1"))
        assertEquals(LinkWire.Path.USB, path("::1"))
        assertEquals(LinkWire.Path.WIFI, path("10.0.0.5"))
    }
}
