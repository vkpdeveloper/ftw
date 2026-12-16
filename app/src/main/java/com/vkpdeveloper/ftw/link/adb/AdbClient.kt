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

    /** Runs [line] (already quoted for sh) and returns what it printed, at most [maxBytes]. */
    fun run(line: String, timeoutMs: Int, maxBytes: Int = 1_000_000, stdin: InputStream? = null, stdinSize: Long = 0): Output =
        connect(timeoutMs).use { conn ->
            val service = "exec:$line 2>&1; code=\$?; printf '\\n%s%s\\n' $MARK \"\$code\""
            val output = conn.exec(service, maxBytes, stdin, stdinSize)
            parse(output.first, output.second)
        }

    private fun connect(timeoutMs: Int): Connection {
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(host, port), CONNECT_MS)
            raw.soTimeout = timeoutMs
            raw.tcpNoDelay = true
            AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, AdbMessage.MAX_PAYLOAD, BANNER).write(raw.getOutputStream())
            val first = AdbMessage.read(raw.getInputStream())
            if (first.command != AdbMessage.STLS) throw IOException("Wireless debugging answered without TLS (${AdbMessage.name(first.command)})")
            AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0).write(raw.getOutputStream())
            val tls = AdbTls.context(key).socketFactory.createSocket(raw, host, port, true) as SSLSocket
            tls.useClientMode = true
            try {
                tls.startHandshake()
            } catch (e: javax.net.ssl.SSLException) {
                // adbd ends the handshake when it doesn't know the key.
                throw NotPaired()
            }
            val input = tls.inputStream
            val out = tls.outputStream
            var hello = AdbMessage.read(input)
            while (hello.command != AdbMessage.CNXN) {
                if (hello.command == AdbMessage.AUTH) throw NotPaired()
                hello = AdbMessage.read(input)
            }
            return Connection(tls, input, out, minOf(hello.arg1.takeIf { it > 0 } ?: 4096, CHUNK))
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    private class Connection(val socket: Socket, val input: InputStream, val out: OutputStream, val maxData: Int) : AutoCloseable {
        private val local = 1

        /** Opens [service], sends [stdin] if given, and collects what comes back until adbd closes the stream. */
        fun exec(service: String, maxBytes: Int, stdin: InputStream?, stdinSize: Long): Pair<ByteArray, Boolean> {
            AdbMessage(AdbMessage.OPEN, local, 0, (service + "\u0000").toByteArray(Charsets.UTF_8)).write(out)
            val collected = ByteArrayOutputStream()
            var cut = false
            var remote = 0
            fun take(m: AdbMessage): Boolean {
                when (m.command) {
                    AdbMessage.WRTE -> {
                        val room = maxBytes - collected.size()
                        if (m.payload.size > room) cut = true
                        if (room > 0) collected.write(m.payload, 0, minOf(room, m.payload.size))
                        AdbMessage(AdbMessage.OKAY, local, m.arg0).write(out)
                    }
                    AdbMessage.CLSE -> return false
                }
                return true
            }
            // Wait for adbd to accept the stream.
            while (true) {
                val m = AdbMessage.read(input)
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
                        val m = AdbMessage.read(input)
                        if (m.command == AdbMessage.OKAY) break
                        if (!take(m)) return collected.toByteArray() to cut
                    }
                }
            }
            while (true) {
                val m = AdbMessage.read(input)
                if (!take(m)) break
            }
            runCatching { AdbMessage(AdbMessage.CLSE, local, remote).write(out) }
            return collected.toByteArray() to cut
        }

        override fun close() {
            runCatching { socket.close() }
        }
    }

    companion object {
        private const val CONNECT_MS = 3_000
        private const val CHUNK = 256 * 1024
        const val MARK = "__CALMOS_EXIT_"
        private val BANNER = "host::features=shell_v2,cmd,stat_v2,ls_v2,fixed_push_mkdir,apex,abb,abb_exec\u0000".toByteArray(Charsets.UTF_8)

        /** Splits the exit code CalmOS's wrapper printed off the command's own output. */
        fun parse(bytes: ByteArray, cut: Boolean): Output {
            val text = String(bytes, Charsets.UTF_8)
            val at = text.lastIndexOf("\n$MARK")
            if (at < 0) return Output(text, null, cut)
            val code = text.substring(at + 1 + MARK.length).trim().toIntOrNull()
            return Output(text.substring(0, at), code, cut)
        }
    }
}
