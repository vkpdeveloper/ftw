package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class LinkOutboxTest {

    private fun json(name: String) = listOf(LinkWire.json(name))
    private fun chunk(stream: Int, size: Int = 10) = LinkWire.streamChunk(stream, ByteArray(size))
    private fun LinkOutbox.drain(): List<String> {
        val out = ArrayList<String>()
        while (true) {
            val item = poll() ?: break
            out += item.plains.joinToString("+") { plain ->
                if (plain[0] == LinkWire.KIND_STREAM) "s${LinkWire.streamId(plain)}" else String(plain, 1, plain.size - 1)
            }
        }
        return out
    }

    @Test
    fun controlOvertakesQueuedChunks() {
        val box = LinkOutbox()
        repeat(3) { assertTrue(box.putChunk(2, chunk(2), wait = true)) }
        box.putMessage(json("pong"))
        box.putMessage(json("ack"), stream = 7)
        assertEquals(listOf("pong", "ack", "s2", "s2", "s2"), box.drain())
    }

    @Test
    fun streamsTakeTurns() {
        val box = LinkOutbox()
        repeat(2) { box.putChunk(2, chunk(2), wait = true) }
        repeat(3) { box.putChunk(4, chunk(4), wait = false) }
        assertEquals(listOf("s2", "s4", "s2", "s4", "s4"), box.drain())
    }

    @Test
    fun liveStreamsGoBeforeFiles() {
        val box = LinkOutbox()
        repeat(3) { box.putChunk(2, chunk(2), wait = true) }
        repeat(2) { box.putChunk(4, chunk(4), wait = false, live = true) }
        box.putChunk(6, chunk(6), wait = false, live = true)
        box.putMessage(json("pong"))
        assertEquals(listOf("pong", "s4", "s6", "s4", "s2", "s2", "s2"), box.drain())
    }

    @Test
    fun liveChunkArrivingMidFileOvertakesTheRestOfTheFile() {
        val box = LinkOutbox()
        repeat(3) { box.putChunk(2, chunk(2), wait = true) }
        assertEquals(listOf("s2"), listOfNotNull(box.poll()).map { "s${LinkWire.streamId(it.plains[0])}" })
        box.putChunk(4, chunk(4), wait = false, live = true)
        box.putMessage(json("end4"), stream = 4)
        assertEquals(listOf("s4", "end4", "s2", "s2"), box.drain())
        // Once its queue ran dry the stream is no longer ahead until it sends live chunks again.
        box.putChunk(2, chunk(2), wait = true)
        box.putChunk(4, chunk(4), wait = true)
        assertEquals(listOf("s2", "s4"), box.drain())
    }

    @Test
    fun droppedLiveStreamNoLongerGoesFirst() {
        val box = LinkOutbox()
        box.putChunk(2, chunk(2), wait = true)
        box.putChunk(4, chunk(4), wait = false, live = true)
        box.dropStream(4)
        box.putChunk(4, chunk(4), wait = true)
        assertEquals(listOf("s2", "s4"), box.drain())
    }

    @Test
    fun streamEndStaysBehindItsChunks() {
        val box = LinkOutbox()
        box.putChunk(2, chunk(2), wait = true)
        box.putChunk(2, chunk(2), wait = true)
        box.putMessage(json("end2"), stream = 2)
        box.putMessage(json("ping"))
        box.putMessage(json("end4"), stream = 4)
        assertEquals(listOf("ping", "end4", "s2", "s2", "end2"), box.drain())
    }

    @Test
    fun multiPartMessagesStayTogether() {
        val box = LinkOutbox()
        box.putMessage(listOf(LinkWire.json("a"), LinkWire.json("b")))
        assertEquals(listOf("a+b"), box.drain())
    }

    @Test
    fun droppedStreamKeepsItsMessages() {
        val box = LinkOutbox()
        box.putChunk(2, chunk(2, 100), wait = true)
        box.putMessage(json("end2"), stream = 2)
        box.putChunk(4, chunk(4, 100), wait = true)
        box.dropStream(2)
        assertEquals(105L, box.queuedBulkBytes)
        assertEquals(listOf("end2", "s4"), box.drain())
        assertEquals(0L, box.queuedBulkBytes)
    }

    @Test
    fun sendersWaitForRoomButVideoNeverDoes() {
        val box = LinkOutbox(bulkCap = 200)
        repeat(2) { assertTrue(box.putChunk(2, chunk(2, 95), wait = true)) }
        assertTrue(box.putChunk(4, chunk(4, 95), wait = false))
        val done = CountDownLatch(1)
        Thread {
            box.putChunk(2, chunk(2, 95), wait = true)
            done.countDown()
        }.start()
        assertFalse(done.await(200, TimeUnit.MILLISECONDS))
        box.poll()
        assertFalse(done.await(100, TimeUnit.MILLISECONDS))
        box.poll()
        assertTrue(done.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun waitingSenderStopsWhenCancelledOrClosed() {
        val box = LinkOutbox(bulkCap = 10)
        box.putChunk(2, chunk(2), wait = true)
        val cancelled = AtomicBoolean(false)
        val afterCancel = AtomicBoolean(true)
        val cancelDone = CountDownLatch(1)
        Thread {
            afterCancel.set(box.putChunk(2, chunk(2), wait = true) { cancelled.get() })
            cancelDone.countDown()
        }.start()
        assertFalse(cancelDone.await(100, TimeUnit.MILLISECONDS))
        cancelled.set(true)
        box.wake()
        assertTrue(cancelDone.await(2, TimeUnit.SECONDS))
        assertFalse(afterCancel.get())

        val afterClose = AtomicBoolean(true)
        val closeDone = CountDownLatch(1)
        Thread {
            afterClose.set(box.putChunk(4, chunk(4), wait = true))
            closeDone.countDown()
        }.start()
        assertFalse(closeDone.await(100, TimeUnit.MILLISECONDS))
        box.close()
        assertTrue(closeDone.await(2, TimeUnit.SECONDS))
        assertFalse(afterClose.get())
    }

    @Test
    fun closeDropsChunksButSendsQueuedMessages() {
        val box = LinkOutbox()
        box.putChunk(2, chunk(2), wait = true)
        box.putMessage(json("unpair"))
        box.close()
        assertFalse(box.putMessage(json("late")))
        assertEquals("unpair", String(box.take()!!.plains[0], 1, 6))
        assertNull(box.take())
    }

    @Test
    fun takeWaitsForWork() {
        val box = LinkOutbox()
        val got = AtomicReference<LinkOutbox.Item?>()
        val done = CountDownLatch(1)
        Thread {
            got.set(box.take())
            done.countDown()
        }.start()
        assertFalse(done.await(100, TimeUnit.MILLISECONDS))
        box.putMessage(json("hi"))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue(got.get()!!.json)
    }

    @Test
    fun framesWrittenWithoutFlushReadBack() {
        val out = ByteArrayOutputStream()
        val frames = listOf(ByteArray(0), ByteArray(300) { it.toByte() }, ByteArray(LinkWire.MAX_FRAME) { 7 })
        frames.forEach { LinkWire.writeFrame(out, it, flush = false) }
        val bytes = out.toByteArray()
        assertEquals(0, bytes[0].toInt())
        assertEquals(1, bytes[2].toInt() and 0xFF)
        assertEquals(44, bytes[3].toInt() and 0xFF)
        val input = DataInputStream(bytes.inputStream())
        frames.forEach { assertArrayEquals(it, LinkWire.readFrame(input)) }
    }

    @Test
    fun reusedCipherMatchesAFreshCipherPerFrame() {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val sender = NoiseCipher(key.copyOf())
        val receiver = NoiseCipher(key.copyOf())
        val random = java.util.Random(1)
        for (n in 0 until 2_000) {
            val plain = ByteArray(random.nextInt(2_000)).also { random.nextBytes(it) }
            val iv = ByteArray(12)
            for (i in 0 until 8) iv[4 + i] = (n.toLong() ushr (56 - 8 * i)).toByte()
            val expected = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD(ByteArray(0))
                doFinal(plain)
            }
            val sealed = sender.encrypt(ByteArray(0), plain)
            assertArrayEquals("frame $n", expected, sealed)
            assertArrayEquals("frame $n", plain, receiver.decrypt(ByteArray(0), sealed))
        }
        assertEquals(2_000L, sender.nonce)
        assertEquals(2_000L, receiver.nonce)
    }

    @Test(expected = NoiseException::class)
    fun framesOutOfOrderFail() {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val sender = NoiseCipher(key.copyOf())
        val receiver = NoiseCipher(key.copyOf())
        sender.encrypt(ByteArray(0), "first".toByteArray())
        receiver.decrypt(ByteArray(0), sender.encrypt(ByteArray(0), "second".toByteArray()))
    }
}
