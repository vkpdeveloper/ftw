package com.vkpdeveloper.ftw.link.adb

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

/**
 * A small adb client for the phone's own adbd over Wireless debugging: connects
 * with TLS as a paired key ([AdbKeyMaterial]) and runs one command per
 * connection through adb's `exec:` service, the way `adb exec-out` and
 * `adb install` do. Nothing else of adb (sync, forward, root) is here.
 */
class AdbClient(private val key: AdbKeyMaterial, private val host: String, private val port: Int) {

    /** What a command printed (stdout and stderr together) and its exit code. */
    data class Output(val text: String, val code: Int?, val cut: Boolean)

    /** Throws when the phone's adb no longer trusts this key, so CalmOS has to pair again. */
    class NotPaired : IOException("Wireless debugging doesn't know CalmOS's key; pair again")

    /** Connecting failed, so the command was never sent and may safely go another way. */
    class NoConnection(message: String?, cause: Throwable) : IOException(message, cause)

    /**
     * Runs [line] (already quoted for sh) and returns what it printed, at most
     * [maxBytes]. The whole command, connecting included, ends after [timeoutMs]:
     * the socket closes then, even while output is still coming. Connecting
     * alone may take [connectMs] of that.
     *
     * While [allowed] holds the command may go on: it is checked before
     * connecting, again just before the command is sent, and every [WATCH_MS]
     * from the start (the TLS handshake included); when it stops holding, the
     * socket closes and [Stopped] is thrown.
     */
    fun run(line: String, timeoutMs: Int, maxBytes: Int = 1_000_000, stdin: InputStream? = null, stdinSize: Long = 0, connectMs: Int = timeoutMs, allowed: () -> Boolean = { true }): Output {
        val started = System.nanoTime()
        val deadline = started + timeoutMs * 1_000_000L
        val connectFor = minOf(connectMs, timeoutMs)
        return Guard(allowed, started + connectFor * 1_000_000L).use { guard ->
            try {
                connect(connectFor, guard).use { conn ->
                    guard.deadline = deadline
                    conn.deadline = deadline
                    // Last look before the command goes; from here the guard's watcher closes the socket on Stop.
                    guard.check()
                    val service = "exec:$line 2>&1; code=\$?; printf '\\n%s%s\\n' $MARK \"\$code\""
                    val output = conn.exec(service, maxBytes, stdin, stdinSize)
                    if (guard.stopped) throw Stopped()
                    parse(output.bytes, output.cut, output.tail)
                }
            } catch (e: IOException) {
                if (guard.stopped && e !is Stopped) throw Stopped()
                if (guard.late && e !is NoConnection) throw IOException(TOO_LONG, e)
                throw e
            }
        }
    }

    /** The command ended because whoever started it no longer allows it (Stop on the phone, Dev Mode off). */
    class Stopped : IOException("Stopped")

    private fun connect(timeoutMs: Int, guard: Guard): Connection {
        val raw = Socket()
        try {
            // Registered before connecting, so Stop or the deadline closes it even mid-handshake.
            guard.socket = raw
            guard.check()
            raw.connect(InetSocketAddress(host, port), CONNECT_MS)
            raw.soTimeout = timeoutMs
            raw.tcpNoDelay = true
            AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, AdbMessage.MAX_PAYLOAD, BANNER).write(raw.getOutputStream())
            val first = AdbMessage.read(raw.getInputStream())
            if (first.command != AdbMessage.STLS) throw IOException("Wireless debugging answered without TLS (${AdbMessage.name(first.command)})")
            AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0).write(raw.getOutputStream())
            val tls = AdbTls.context(key).socketFactory.createSocket(raw, host, port, true) as SSLSocket
            tls.useClientMode = true
            val input: InputStream
            val out: OutputStream
            var hello: AdbMessage
            try {
                tls.startHandshake()
                input = tls.inputStream
                out = tls.outputStream
                // Under TLS 1.3 adbd's refusal of the key can arrive with its first message, not the handshake.
                hello = AdbMessage.read(input)
                while (hello.command != AdbMessage.CNXN) {
                    if (hello.command == AdbMessage.AUTH) throw NotPaired()
                    hello = AdbMessage.read(input)
                }
            } catch (e: javax.net.ssl.SSLException) {
                // adbd refuses an unknown key with a certificate alert; any other end (Wi-Fi dropped, Wireless
                // debugging turned off) is a connection error to retry, and keeps the pairing.
                if (refusedKey(e)) throw NotPaired()
                throw IOException("Wireless debugging closed the connection: ${e.message}", e)
            }
            return Connection(tls, input, out, minOf(hello.arg1.takeIf { it > 0 } ?: 4096, CHUNK))
        } catch (e: Exception) {
            runCatching { raw.close() }
            if (e is Stopped || e is NotPaired) throw e
            throw NoConnection(if (guard.late) TOO_LONG else e.message, e)
        }
    }

    /** What a command sent back: up to the cap, whether it was cut, and its last bytes, where the exit code is. */
    private class Collected(val bytes: ByteArray, val cut: Boolean, val tail: ByteArray)

    /**
     * Watches one command from before it connects: closes its socket as soon as
     * [allowed] stops holding or [deadline] passes, ending a handshake, a read
     * (a half-read message included) or a blocked write under way.
     */
    private class Guard(private val allowed: () -> Boolean, @Volatile var deadline: Long) : AutoCloseable {
        @Volatile var socket: Socket? = null
        /** Set once the command was no longer allowed. */
        @Volatile var stopped = false
        /** Set once the deadline passed. */
        @Volatile var late = false

        private val watcher = Thread {
            try {
                while (true) {
                    Thread.sleep(WATCH_MS)
                    if (!allowed()) {
                        stopped = true
                        runCatching { socket?.close() }
                        return@Thread
                    }
                    if (System.nanoTime() > deadline) {
                        late = true
                        runCatching { socket?.close() }
                        return@Thread
                    }
                }
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; name = "adb-watch"; start() }

        /** Throws [Stopped], closing the socket, when the command may no longer go. */
        fun check() {
            if (stopped || !allowed()) {
                stopped = true
                runCatching { socket?.close() }
                throw Stopped()
            }
        }

        override fun close() = watcher.interrupt()
    }

    private class Connection(val socket: Socket, val input: InputStream, val out: OutputStream, val maxData: Int) : AutoCloseable {
        private val local = 1
        /** When the command must be over, by System.nanoTime. */
        var deadline = Long.MAX_VALUE

        /** The next message, waiting no longer than the deadline allows. */
        private fun next(): AdbMessage {
            val left = (deadline - System.nanoTime()) / 1_000_000L
            if (left <= 0) throw IOException(TOO_LONG)
            socket.soTimeout = left.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            return AdbMessage.read(input)
        }

        /** Opens [service], sends [stdin] if given, and collects what comes back until adbd closes the stream. */
        fun exec(service: String, maxBytes: Int, stdin: InputStream?, stdinSize: Long): Collected {
            AdbMessage(AdbMessage.OPEN, local, 0, (service + "\u0000").toByteArray(Charsets.UTF_8)).write(out)
            val collected = ByteArrayOutputStream()
            var cut = false
            var remote = 0
            var tail = ByteArray(0)
            fun done() = Collected(collected.toByteArray(), cut, tail)
            fun take(m: AdbMessage): Boolean {
                when (m.command) {
                    AdbMessage.WRTE -> {
                        val room = maxBytes - collected.size()
                        if (m.payload.size > room) cut = true
                        if (room > 0) collected.write(m.payload, 0, minOf(room, m.payload.size))
                        tail = (tail + m.payload).takeLast(TAIL).toByteArray()
                        AdbMessage(AdbMessage.OKAY, local, m.arg0).write(out)
                    }
                    AdbMessage.CLSE -> return false
                }
                return true
            }
            // Wait for adbd to accept the stream.
            while (true) {
                val m = next()
                if (m.command == AdbMessage.OKAY) { remote = m.arg0; break }
                if (m.command == AdbMessage.CLSE) throw IOException("adb refused the command")
            }
            if (stdin != null) {
                val buffer = ByteArray(maxData)
                var left = stdinSize
                while (left > 0) {
                    val n = stdin.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n < 0) throw IOException("The file ended early")
                    left -= n
                    AdbMessage(AdbMessage.WRTE, local, remote, buffer.copyOf(n)).write(out)
                    // One write in flight at a time: wait for adbd's OKAY, answering its output meanwhile.
                    while (true) {
                        val m = next()
                        if (m.command == AdbMessage.OKAY) break
                        if (!take(m)) return done()
                    }
                }
            }
            while (true) {
                val m = next()
                if (!take(m)) break
            }
            runCatching { AdbMessage(AdbMessage.CLSE, local, remote).write(out) }
            return done()
        }

        override fun close() {
            runCatching { socket.close() }
        }
    }

    companion object {
        private const val CONNECT_MS = 3_000
        private const val TOO_LONG = "The command took too long"
        private const val CHUNK = 256 * 1024
        /** How often a running command checks that it is still allowed. */
        internal const val WATCH_MS = 100L

        /** Whether [e] is adbd refusing CalmOS's certificate, rather than the connection ending. */
        internal fun refusedKey(e: Throwable): Boolean =
            generateSequence(e) { it.cause }.take(5).any { (it.message ?: "").contains("certificate", ignoreCase = true) }
        /** Enough of the end of the output to hold the exit-code line. */
        private const val TAIL = 64
        const val MARK = "__CALMOS_EXIT_"
        private val BANNER = "host::features=shell_v2,cmd,stat_v2,ls_v2,fixed_push_mkdir,apex,abb,abb_exec\u0000".toByteArray(Charsets.UTF_8)

        /**
         * Splits the exit code CalmOS's wrapper printed off the command's own
         * output. When the output was cut, the code comes from [tail], the last
         * bytes that arrived.
         */
        fun parse(bytes: ByteArray, cut: Boolean, tail: ByteArray = bytes): Output {
            val text = String(bytes, Charsets.UTF_8)
            val at = text.lastIndexOf("\n$MARK")
            val shown = if (at < 0) text else text.substring(0, at)
            // Cut output may hold the marker without its code (or not at all): the code is then in the last bytes.
            val from = if (cut || at < 0) String(tail, Charsets.UTF_8) else text
            val mark = from.lastIndexOf("\n$MARK")
            val code = if (mark < 0) null else from.substring(mark + 1 + MARK.length).trim().toIntOrNull()
            return Output(shown, code, cut)
        }
    }
}
