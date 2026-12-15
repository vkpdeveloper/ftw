package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

class RelayPipeTest {
    private class FakeSocket : RelayPipe.Socket {
        val binary = CopyOnWriteArrayList<ByteArray>()
        val text = CopyOnWriteArrayList<String>()
        override fun send(bytes: ByteArray, offset: Int, length: Int): Boolean {
            binary += bytes.copyOfRange(offset, offset + length)
            return true
        }
        override fun send(text: String): Boolean {
            this.text += text
            return true
        }
        override fun close() = Unit

        val sentBytes: Long get() = binary.sumOf { it.size.toLong() }
    }

    private val computerKey = ByteArray(32) { (32 + it).toByte() }

    @Test
    fun `room id matches the spec's test vector`() {
        val phone = ByteArray(32) { it.toByte() }
        assertEquals("37188e4b8c1a4041eee79d6010b1ab43", LinkWire.relayRoom(phone, computerKey))
    }

    @Test
    fun `writes go out as binary messages of at most 64 KiB, in order`() {
        val socket = FakeSocket()
        val pipe = RelayPipe(socket, computerKey)
        val data = Random(1).nextBytes(200 * 1024)
        pipe.output.write(data)
        assertTrue(socket.binary.all { it.size <= RelayPipe.MAX_MESSAGE })
        assertEquals(4, socket.binary.size)
        val joined = ByteArrayOutputStream().apply { socket.binary.forEach { write(it) } }.toByteArray()
        assertArrayEquals(data, joined)
    }

    @Test
    fun `a writer blocks at the window and goes on when an ack frees room`() {
        val socket = FakeSocket()
        val pipe = RelayPipe(socket, computerKey)
        val data = ByteArray((RelayPipe.WINDOW + RelayPipe.MAX_MESSAGE).toInt())
        var failure: Throwable? = null
        val writer = thread { runCatching { pipe.output.write(data) }.onFailure { failure = it } }
        writer.join(500)
        assertTrue("the writer waits for an ack", writer.isAlive)
        assertEquals(RelayPipe.WINDOW, socket.sentBytes)
        assertEquals(RelayPipe.WINDOW, pipe.unacked)

        pipe.onText("""{"t":"ack","n":${RelayPipe.ACK_EVERY}}""")
        writer.join(2_000)
        assertTrue("the writer finished", !writer.isAlive)
        assertEquals(null, failure)
        assertEquals(data.size.toLong(), socket.sentBytes)
        assertEquals(data.size - RelayPipe.ACK_EVERY, pipe.unacked)
    }

    @Test
    fun `an ack for more than was sent counts only what was sent`() {
        val pipe = RelayPipe(FakeSocket(), computerKey)
        pipe.output.write(ByteArray(1000))
        pipe.onText("""{"t":"ack","n":999999}""")
        assertEquals(0, pipe.unacked)
        pipe.onText("not json")
        pipe.onText("""{"t":"peer"}""")
        assertEquals(0, pipe.unacked)
    }

    @Test
    fun `the reader acks every 128 KiB it has read`() {
        val socket = FakeSocket()
        val pipe = RelayPipe(socket, computerKey)
        repeat(3) { pipe.onBinary(ByteArray(100 * 1024)) }
        val buffer = ByteArray(4096)
        var read = 0
        while (read < 300 * 1024) read += pipe.input.read(buffer)
        assertEquals(listOf("""{"t":"ack","n":131072}""", """{"t":"ack","n":262144}"""), socket.text)
    }

    @Test
    fun `frames split or merged across messages read back whole`() {
        val socket = FakeSocket()
        val pipe = RelayPipe(socket, computerKey)
        val frames = listOf(Random(2).nextBytes(10), Random(3).nextBytes(70), Random(4).nextBytes(60_000))
        val wire = ByteArrayOutputStream().apply { frames.forEach { LinkWire.writeFrame(this, it, flush = false) } }.toByteArray()
        // The first two frames in one message, the third split in three.
        val cuts = listOf(0, 12 + 72, 12 + 72 + 1, 12 + 72 + 30_000, wire.size)
        cuts.zipWithNext().forEach { (from, to) -> pipe.onBinary(wire.copyOfRange(from, to)) }
        val input = DataInputStream(pipe.input)
        frames.forEach { assertArrayEquals(it, LinkWire.readFrame(input)) }
    }

    @Test
    fun `reads time out during the handshake and end once closed`() {
        val pipe = RelayPipe(FakeSocket(), computerKey)
        pipe.setReadTimeout(50)
        val started = System.nanoTime()
        val timedOut = runCatching { pipe.input.read() }.exceptionOrNull()
        assertTrue(timedOut is SocketTimeoutException)
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 40)

        pipe.setReadTimeout(0)
        pipe.onBinary(byteArrayOf(7))
        pipe.onClosed()
        assertEquals(7, pipe.input.read())
        assertEquals(-1, pipe.input.read())
        assertTrue(runCatching { pipe.output.write(1) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `a full window with no ack ends the write`() {
        val pipe = RelayPipe(FakeSocket(), computerKey, ackTimeoutMs = 100)
        val failure = runCatching { pipe.output.write(ByteArray((RelayPipe.WINDOW + 1).toInt())) }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test
    fun `the account connection backs off from 2 s, doubling, to 5 minutes`() {
        val steps = generateSequence(LinkRelay.nextBackoff(0)) { LinkRelay.nextBackoff(it) }.take(10).toList()
        assertEquals(listOf(2_000L, 4_000, 8_000, 16_000, 32_000, 64_000, 128_000, 256_000, 300_000, 300_000), steps)
    }
}
