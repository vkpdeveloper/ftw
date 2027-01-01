package com.vkpdeveloper.ftw.link.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class AdbClientTest {
    /** Plays adbd for one connection: TLS after STLS, then one exec stream. */
    private fun fakeAdbd(server: ServerSocket, phoneKey: AdbKeyMaterial, seen: MutableList<X509Certificate>, services: MutableList<String>, stdin: ByteArrayOutputStream, stdinSize: Int, reply: String, stall: Long = 0, trickle: Long = 0, stallTls: Long = 0) = thread {
        runCatching { server.accept().use { raw ->
            val cnxn = AdbMessage.read(raw.getInputStream())
            check(cnxn.command == AdbMessage.CNXN && cnxn.payload.decodeToString().startsWith("host::"))
            check(cnxn.payload.fold(0) { s, b -> s + (b.toInt() and 0xff) } == AdbMessage.checksum(cnxn.payload))
            AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0).write(raw.getOutputStream())
            check(AdbMessage.read(raw.getInputStream()).command == AdbMessage.STLS)
            if (stallTls > 0) {
                // Never answers the TLS handshake.
                Thread.sleep(stallTls)
                return@use
            }
            val tls = AdbFakes.server(phoneKey, seen).socketFactory.createSocket(raw, "127.0.0.1", raw.port, true) as SSLSocket
            tls.useClientMode = false
            tls.needClientAuth = true
            tls.startHandshake()
            val input = tls.inputStream
            val out = tls.outputStream
            AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, 4096, "device::ro.product.name=fake;features=shell_v2\u0000".toByteArray()).write(out)
            val open = AdbMessage.read(input)
            check(open.command == AdbMessage.OPEN)
            services += open.payload.decodeToString().trimEnd('\u0000')
            val theirs = open.arg0
            val mine = 77
            AdbMessage(AdbMessage.OKAY, mine, theirs).write(out)
            // Take stdin until all of it is in (the client waits for OKAY after each chunk).
            tls.soTimeout = 5_000
            while (stdin.size() < stdinSize) {
                val m = AdbMessage.read(input)
                check(m.command == AdbMessage.WRTE && m.payload.size <= 4096)
                stdin.write(m.payload)
                AdbMessage(AdbMessage.OKAY, mine, theirs).write(out)
            }
            if (trickle > 0) {
                // Part of a message a few bytes at a time, then nothing: each read gets something, so only an
                // overall deadline ends the wait inside the one packet.
                val whole = ByteArrayOutputStream().also { AdbMessage(AdbMessage.WRTE, mine, theirs, reply.toByteArray()).write(it) }.toByteArray()
                for (i in 0 until 3) {
                    out.write(whole, i * 4, 4)
                    out.flush()
                    Thread.sleep(1_000)
                }
                Thread.sleep(trickle)
                return@use
            }
            for (part in reply.chunked(5)) {
                AdbMessage(AdbMessage.WRTE, mine, theirs, part.toByteArray()).write(out)
                check(AdbMessage.read(input).command == AdbMessage.OKAY)
            }
            if (stall > 0) Thread.sleep(stall)
            AdbMessage(AdbMessage.CLSE, mine, theirs).write(out)
            runCatching { AdbMessage.read(input) }
        } }
    }

    @Test
    fun `Stop before the command goes sends nothing`() {
        val ours = AdbFakes.key()
        val phone = AdbFakes.key()
        val services = mutableListOf<String>()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val adbd = fakeAdbd(server, phone, mutableListOf(), services, ByteArrayOutputStream(), 0, "hi\n")
            val client = AdbClient(ours, "127.0.0.1", server.localPort)
            val thrown = runCatching { client.run("'echo' 'hi'", 5_000, allowed = { false }) }.exceptionOrNull()
            adbd.join(5_000)
            assertTrue(thrown is AdbClient.Stopped)
            assertTrue(services.isEmpty())
        }
    }

    @Test
    fun `Stop during the TLS handshake ends it without sending the command`() {
        val ours = AdbFakes.key()
        val phone = AdbFakes.key()
        val services = mutableListOf<String>()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val adbd = fakeAdbd(server, phone, mutableListOf(), services, ByteArrayOutputStream(), 0, "hi\n", stallTls = 5_000)
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            thread { Thread.sleep(500); stop.set(true) }
            val started = System.nanoTime()
            val thrown = runCatching { AdbClient(ours, "127.0.0.1", server.localPort).run("'echo' 'hi'", 20_000, allowed = { !stop.get() }) }.exceptionOrNull()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("$thrown", thrown is AdbClient.Stopped)
            assertTrue("took $tookMs ms", tookMs < 2_000)
            assertTrue(services.isEmpty())
            adbd.join(7_000)
        }
    }

    @Test
    fun `Stop while a command runs closes it`() {
        val ours = AdbFakes.key()
        val phone = AdbFakes.key()
        val services = mutableListOf<String>()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            // adbd prints a little, then keeps the command running for 5 seconds.
            val adbd = fakeAdbd(server, phone, mutableListOf(), services, ByteArrayOutputStream(), 0, "working\n", stall = 5_000)
            val client = AdbClient(ours, "127.0.0.1", server.localPort)
            val started = System.nanoTime()
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            thread { Thread.sleep(500); stop.set(true) }
            val thrown = runCatching { client.run("'sleep' '60'", 20_000, allowed = { !stop.get() }) }.exceptionOrNull()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("$thrown", thrown is AdbClient.Stopped)
            assertEquals(1, services.size)
            assertTrue("took $tookMs ms", tookMs < 3_000)
            adbd.join(10_000)
        }
    }

    @Test
    fun `runs a command over TLS with our certificate and reads its exit code`() {
        val ours = AdbFakes.key()
        val phone = AdbFakes.key()
        val seen = mutableListOf<X509Certificate>()
        val services = mutableListOf<String>()
        val stdin = ByteArrayOutputStream()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val apk = ByteArray(10_000) { it.toByte() }
            val adbd = fakeAdbd(server, phone, seen, services, stdin, apk.size, "Success\n\n${AdbClient.MARK}0\n")
            val out = AdbClient(ours, "127.0.0.1", server.localPort).run("'cmd' 'package' 'install'", 5_000, stdin = ByteArrayInputStream(apk), stdinSize = apk.size.toLong())
            adbd.join(5_000)
            assertEquals("Success\n", out.text)
            assertEquals(0, out.code)
            assertFalse(out.cut)
            assertEquals(ours.certificate, seen.single())
            assertTrue(services.single().startsWith("exec:'cmd' 'package' 'install' 2>&1; code=\$?;"))
            assertEquals(apk.toList(), stdin.toByteArray().toList())
        }
    }

    @Test
    fun `a port nobody listens on is no connection`() {
        val port = ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
        val thrown = runCatching { AdbClient(AdbFakes.key(), "127.0.0.1", port).run("'echo' 'hi'", 5_000) }.exceptionOrNull()
        assertTrue("$thrown", thrown is AdbClient.NoConnection)
    }

    @Test
    fun `a port that never answers is no connection once the time for connecting is over`() {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val client = AdbClient(AdbFakes.key(), "127.0.0.1", server.localPort)
            val started = System.nanoTime()
            val thrown = runCatching { client.run("'echo' 'hi'", 20_000, connectMs = 500) }.exceptionOrNull()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("$thrown", thrown is AdbClient.NoConnection)
            assertTrue("took $tookMs ms", tookMs < 3_000)
        }
    }

    @Test
    fun `a failure after the command was sent is not a missing connection`() {
        val services = mutableListOf<String>()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val adbd = fakeAdbd(server, AdbFakes.key(), mutableListOf(), services, ByteArrayOutputStream(), 1, "")
            val client = AdbClient(AdbFakes.key(), "127.0.0.1", server.localPort)
            val thrown = runCatching { client.run("'cat'", 5_000, stdin = ByteArrayInputStream(ByteArray(0)), stdinSize = 1) }.exceptionOrNull()
            adbd.join(5_000)
            assertTrue("$thrown", thrown is java.io.IOException && thrown !is AdbClient.NoConnection)
            assertEquals(1, services.size)
        }
    }

    @Test
    fun `a command may run longer than connecting may take`() {
        val slow = object : java.io.InputStream() {
            override fun read(): Int {
                Thread.sleep(3_300)
                return 1
            }
        }
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val adbd = fakeAdbd(server, AdbFakes.key(), mutableListOf(), mutableListOf(), ByteArrayOutputStream(), 1, "ok\n\n${AdbClient.MARK}0\n")
            val out = AdbClient(AdbFakes.key(), "127.0.0.1", server.localPort).run("'cat'", 10_000, stdin = slow, stdinSize = 1, connectMs = 3_000)
            adbd.join(5_000)
            assertEquals("ok\n", out.text)
            assertEquals(0, out.code)
        }
    }

    @Test
    fun `output without the exit marker keeps no code`() {
        val parsed = AdbClient.parse("partial out".toByteArray(), cut = true)
        assertEquals("partial out", parsed.text)
        assertNull(parsed.code)
        assertTrue(parsed.cut)
        assertEquals(3, AdbClient.parse("x\n${AdbClient.MARK}3\n".toByteArray(), cut = false).code)
    }

    @Test
    fun `only a certificate alert counts as the key being refused`() {
        assertTrue(AdbClient.refusedKey(javax.net.ssl.SSLHandshakeException("Received fatal alert: certificate_required")))
        assertFalse(AdbClient.refusedKey(javax.net.ssl.SSLHandshakeException("Connection reset by peer")))
    }

    @Test
    fun `cut output still gets its exit code from the last bytes`() {
        val parsed = AdbClient.parse("partial".toByteArray(), cut = true, tail = "ut\n${AdbClient.MARK}7\n".toByteArray())
        assertEquals("partial", parsed.text)
        assertEquals(7, parsed.code)
        assertTrue(parsed.cut)
    }

    @Test
    fun `cut output that kept the marker but not its code still gets the code`() {
        val parsed = AdbClient.parse("out\n${AdbClient.MARK}".toByteArray(), cut = true, tail = "out\n${AdbClient.MARK}3\n".toByteArray())
        assertEquals("out", parsed.text)
        assertEquals(3, parsed.code)
    }

    @Test
    fun `a packet that stops halfway still ends at the deadline`() {
        val ours = AdbFakes.key()
        val phone = AdbFakes.key()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val adbd = fakeAdbd(server, phone, mutableListOf(), mutableListOf(), ByteArrayOutputStream(), 0, "hello there\n", trickle = 6_000)
            val started = System.nanoTime()
            val thrown = runCatching { AdbClient(ours, "127.0.0.1", server.localPort).run("'echo' 'hi'", 2_500) }.exceptionOrNull()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("$thrown", thrown is java.io.IOException && thrown !is AdbClient.Stopped)
            assertTrue("took $tookMs ms", tookMs < 3_400)
            adbd.join(8_000)
        }
    }
}
