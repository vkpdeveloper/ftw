package com.vkpdeveloper.ftw.link

import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** The byte-level parts of docs/companion-protocol.md that need no Android. */
object LinkWire {
    const val PORT = 47811
    const val SERVICE_TYPE = "_calmos._tcp"
    const val PROLOGUE = "calmos-companion-v1"
    const val MAX_FRAME = 65535
    const val MAX_CHUNK = 60_000

    const val KIND_JSON: Byte = 0x01
    const val KIND_STREAM: Byte = 0x02
    /** Part of a JSON message too big for one transport message; the next [KIND_JSON] carries the end. */
    const val KIND_JSON_PART: Byte = 0x03

    /** Close and reconnect before the nonce gets anywhere near its end. */
    const val NONCE_LIMIT = 1L shl 62

    fun readFrame(input: DataInputStream): ByteArray {
        val length = input.readUnsignedShort()
        val frame = ByteArray(length)
        input.readFully(frame)
        return frame
    }

    fun writeFrame(output: OutputStream, frame: ByteArray, flush: Boolean = true) {
        require(frame.size <= MAX_FRAME) { "Frame too big" }
        output.write(frame.size ushr 8)
        output.write(frame.size and 0xFF)
        output.write(frame)
        if (flush) output.flush()
    }

    fun json(text: String): ByteArray = byteArrayOf(KIND_JSON) + text.toByteArray(Charsets.UTF_8)

    fun streamChunk(stream: Int, bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): ByteArray {
        val out = ByteArray(5 + length)
        out[0] = KIND_STREAM
        for (i in 0 until 4) out[1 + i] = (stream ushr (24 - 8 * i)).toByte()
        System.arraycopy(bytes, offset, out, 5, length)
        return out
    }

    fun streamId(plain: ByteArray): Int {
        if (plain.size < 5) throw EOFException("Short stream chunk")
        var id = 0
        for (i in 1..4) id = (id shl 8) or (plain[i].toInt() and 0xFF)
        return id
    }

    /** Lowercase hex of the first 8 bytes of SHA-256(public key). */
    fun fingerprint(publicKey: ByteArray): String = hex(NoiseXX.sha256(publicKey).copyOf(8))

    /** Six digits both screens show: SHA-256("calmos-pair" || h), first 4 bytes big-endian, mod 1 000 000. */
    fun pairingCode(handshakeHash: ByteArray): String {
        val digest = NoiseXX.sha256("calmos-pair".toByteArray(Charsets.US_ASCII) + handshakeHash)
        var value = 0L
        for (i in 0 until 4) value = (value shl 8) or (digest[i].toLong() and 0xFF)
        return (value % 1_000_000).toString().padStart(6, '0')
    }

    enum class Path(val label: String) { WIFI("Same Wi-Fi"), TAILSCALE("Tailscale"), USB("USB cable") }

    /**
     * Tailscale hands out 100.64.0.0/10 and fd7a:115c:a1e0::/48. A computer on
     * this phone's own loopback came through `adb forward` over the USB cable.
     * Everything else counts as the local network.
     */
    fun pathOf(address: InetAddress): Path {
        if (address.isLoopbackAddress) return Path.USB
        val bytes = address.address
        val tailscale = when (address) {
            is Inet4Address -> bytes[0].toInt() and 0xFF == 100 && bytes[1].toInt() and 0xC0 == 64
            is Inet6Address -> bytes.size == 16 &&
                bytes[0] == 0xfd.toByte() && bytes[1] == 0x7a.toByte() &&
                bytes[2] == 0x11.toByte() && bytes[3] == 0x5c.toByte() &&
                bytes[4] == 0xa1.toByte() && bytes[5] == 0xe0.toByte()
            else -> false
        }
        return if (tailscale) Path.TAILSCALE else Path.WIFI
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun unhex(text: String): ByteArray {
        require(text.length % 2 == 0) { "Odd hex" }
        return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
