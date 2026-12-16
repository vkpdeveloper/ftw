package com.vkpdeveloper.ftw.link.adb

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One adb packet: a 24-byte little-endian header and its payload (adb's protocol.txt). */
class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray = ByteArray(0)) {

    fun write(out: OutputStream) {
        val header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(payload.size).putInt(checksum(payload)).putInt(command.inv())
        out.write(header.array())
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    override fun toString() = "${name(command)}($arg0, $arg1, ${payload.size} bytes)"

    companion object {
        const val HEADER = 24
        const val SYNC = 0x434e5953
        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43
        const val WRTE = 0x45545257
        const val STLS = 0x534c5453
        const val VERSION = 0x01000001
        const val STLS_VERSION = 0x01000000
        const val MAX_PAYLOAD = 1024 * 1024

        /** adb's checksum: the sum of the payload's bytes, which old devices still check on the first packet. */
        fun checksum(payload: ByteArray): Int = payload.fold(0) { sum, b -> sum + (b.toInt() and 0xff) }

        fun read(input: InputStream): AdbMessage {
            val header = ByteArray(HEADER)
            readFully(input, header)
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = buf.int
            val arg0 = buf.int
            val arg1 = buf.int
            val length = buf.int
            buf.int
            val magic = buf.int
            if (magic != command.inv()) throw java.io.IOException("Not an adb packet")
            if (length < 0 || length > MAX_PAYLOAD) throw java.io.IOException("adb packet too big")
            val payload = ByteArray(length)
            readFully(input, payload)
            return AdbMessage(command, arg0, arg1, payload)
        }

        fun readFully(input: InputStream, into: ByteArray) {
            var at = 0
            while (at < into.size) {
                val n = input.read(into, at, into.size - at)
                if (n < 0) throw EOFException("adb closed the connection")
                at += n
            }
        }

        fun name(command: Int): String = when (command) {
            CNXN -> "CNXN"; AUTH -> "AUTH"; OPEN -> "OPEN"; OKAY -> "OKAY"; CLSE -> "CLSE"; WRTE -> "WRTE"; STLS -> "STLS"; SYNC -> "SYNC"
            else -> "%08x".format(command)
        }
    }
}
