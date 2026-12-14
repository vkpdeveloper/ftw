package com.vkpdeveloper.ftw.link

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException

/**
 * A relay WebSocket as a byte pipe (docs/companion-protocol-relay.md). Binary
 * messages in, joined in order, are [input]; [output] goes out as binary
 * messages of at most [MAX_MESSAGE] bytes.
 *
 * Acks stand in for TCP's back-pressure, which ends at the relay: this side
 * acks every [ACK_EVERY] bytes the connection has read (not merely received,
 * so a slow reader holds the computer back), and a write blocks while
 * [WINDOW] bytes wait for the computer's ack, as a write to a full socket
 * would. So nothing above this pipe needs to know it is not TCP.
 */
internal class RelayPipe(
    private val socket: Socket,
    override val expectedPeer: ByteArray,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
) : LinkPipe {
    /** The WebSocket underneath; sends from any thread. */
    interface Socket {
        fun send(bytes: ByteArray, offset: Int, length: Int): Boolean
        fun send(text: String): Boolean
        fun close()
    }

    override val path = LinkWire.Path.RELAY
    override val address = "relay"

    private val lock = Object()
    private val incoming = ArrayDeque<ByteArray>()
    /** Read position in the first of [incoming]. */
    private var headAt = 0
    private var queued = 0L
    private var consumed = 0L
    private var lastAck = 0L
    private var sent = 0L
    private var acked = 0L
    private var closed = false
    private var readTimeoutMs = 0

    /** A binary message from the computer. */
    fun onBinary(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val overflow = synchronized(lock) {
            if (closed) return
            // The computer may only have WINDOW unacked: far more means it ignores acks.
            if (queued + bytes.size > MAX_QUEUED) {
                true
            } else {
                incoming.addLast(bytes)
                queued += bytes.size
                lock.notifyAll()
                false
            }
        }
        if (overflow) close()
    }

    /** A text message from the computer: only acks are expected here. */
    fun onText(text: String) {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (message.optString("t") != "ack") return
        val n = message.optLong("n", -1)
        if (n < 0) return
        synchronized(lock) {
            acked = maxOf(acked, minOf(n, sent))
            lock.notifyAll()
        }
    }

    /** The WebSocket is gone; reads end once what came is read, writes fail. */
    fun onClosed() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n: Int
            var ack = -1L
            synchronized(lock) {
                val deadline = if (readTimeoutMs > 0) System.currentTimeMillis() + readTimeoutMs else 0L
                while (incoming.isEmpty() && !closed) {
                    if (deadline == 0L) {
                        lock.wait()
                    } else {
                        val left = deadline - System.currentTimeMillis()
                        if (left <= 0) throw SocketTimeoutException("Relay read timed out")
                        lock.wait(left)
                    }
                }
                val first = incoming.firstOrNull() ?: return -1
                n = minOf(len, first.size - headAt)
                System.arraycopy(first, headAt, b, off, n)
                headAt += n
                if (headAt == first.size) {
                    incoming.removeFirst()
                    headAt = 0
                }
                queued -= n
                consumed += n
                if (consumed - lastAck >= ACK_EVERY) {
                    lastAck = consumed
                    ack = consumed
                }
            }
            if (ack >= 0) socket.send("{\"t\":\"ack\",\"n\":$ack}")
            return n
        }

        override fun available(): Int = synchronized(lock) { queued.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var at = off
            val end = off + len
            while (at < end) {
                val n = minOf(MAX_MESSAGE, end - at)
                synchronized(lock) {
                    // A computer that stops acking is gone, as a socket nobody reads from times out.
                    var waitedFor = acked
                    var deadline = System.currentTimeMillis() + ackTimeoutMs
                    while (!closed && sent - acked + n > WINDOW) {
                        if (acked != waitedFor) {
                            waitedFor = acked
                            deadline = System.currentTimeMillis() + ackTimeoutMs
                        }
                        val left = deadline - System.currentTimeMillis()
                        if (left <= 0) throw IOException("No ack from the computer")
                        lock.wait(left)
                    }
                    if (closed) throw IOException("Relay connection closed")
                    sent += n
                }
                if (!socket.send(b, at, n)) throw IOException("Relay connection closed")
                at += n
            }
        }
    }

    /** Bytes sent the computer has not acked yet, for tests. */
    internal val unacked: Long get() = synchronized(lock) { sent - acked }

    override fun setReadTimeout(ms: Int) {
        synchronized(lock) { readTimeoutMs = ms }
    }

    override fun close() {
        onClosed()
        socket.close()
    }

    companion object {
        /** Most a side keeps sent and not acked. */
        const val WINDOW = 4L shl 20
        /** A side acks once it has read this much more since its last ack. */
        const val ACK_EVERY = 128L * 1024
        /** Largest binary message sent; the relay takes up to 1 MiB. */
        const val MAX_MESSAGE = 64 * 1024
        /** A full window with no ack for this long ends the connection. */
        const val ACK_TIMEOUT_MS = 30_000L
        /** More than this waiting to be read means the computer ignores acks. */
        private const val MAX_QUEUED = 2 * WINDOW
    }
}
