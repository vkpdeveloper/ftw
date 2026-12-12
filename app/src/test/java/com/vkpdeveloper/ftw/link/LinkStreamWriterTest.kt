package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class LinkStreamWriterTest {

    /** Records what reaches it and on which thread; [hold] holds writes until opened. */
    private class FakeSink(val failOnWrite: Int = -1) : LinkStreamSink {
        val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
        val threads: MutableSet<Thread> = Collections.synchronizedSet(HashSet())
        var hold = CountDownLatch(0)
        val writing = CountDownLatch(1)
        val done = CountDownLatch(1)
        private var writes = 0

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            threads += Thread.currentThread()
            writing.countDown()
            hold.await(5, TimeUnit.SECONDS)
            if (++writes == failOnWrite) throw IOException("disk full")
            calls += "w${bytes[offset]}:$length"
        }

        override fun end(sha256: String?) {
            threads += Thread.currentThread()
            calls += "end:$sha256"
            done.countDown()
        }

        override fun cancel() {
            threads += Thread.currentThread()
            calls += "cancel"
            done.countDown()
        }
    }

    private fun bytes(tag: Int, size: Int) = ByteArray(size) { tag.toByte() }

    @Test
    fun writesAndEndReachTheSinkInOrderOffTheCallingThread() {
        val sink = FakeSink()
        val failures = AtomicInteger()
        val writer = LinkStreamWriter(sink, { _, _ -> failures.incrementAndGet() })
        // An offset into a frame, as the reader passes it; the frame is reused right after.
        val frame = bytes(9, 10).also { it[5] = 1; it[6] = 1; it[7] = 1 }
        writer.write(frame, 5, 3)
        frame.fill(0)
        writer.write(bytes(2, 4), 0, 4)
        writer.end("abc")
        assertTrue(sink.done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("w1:3", "w2:4", "end:abc"), sink.calls)
        assertFalse(Thread.currentThread() in sink.threads)
        assertEquals(1, sink.threads.size)
        assertEquals(0, failures.get())
        assertEquals(0L, writer.queuedBytes)
    }

    @Test
    fun endDoesNotBlockTheReaderAndWaitsForSlowWrites() {
        val sink = FakeSink()
        sink.hold = CountDownLatch(1)
        val writer = LinkStreamWriter(sink, { _, _ -> })
        writer.write(bytes(1, 10), 0, 10)
        assertTrue(sink.writing.await(5, TimeUnit.SECONDS))
        // The disk is stuck on the first write; the reader still gets past the end straight away.
        val started = System.nanoTime()
        writer.end(null)
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 500)
        assertFalse(sink.done.await(100, TimeUnit.MILLISECONDS))
        sink.hold.countDown()
        assertTrue(sink.done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("w1:10", "end:null"), sink.calls)
    }

    @Test
    fun readerBlocksOnlyWhileTheQueueIsFull() {
        val sink = FakeSink()
        sink.hold = CountDownLatch(1)
        val writer = LinkStreamWriter(sink, { _, _ -> }, maxQueued = 100)
        writer.write(bytes(1, 60), 0, 60)
        assertTrue(sink.writing.await(5, TimeUnit.SECONDS))
        val second = CountDownLatch(1)
        Thread {
            writer.write(bytes(2, 60), 0, 60)
            second.countDown()
        }.start()
        // 60 + 60 would be over 100: the reader waits, holding no more than the bound.
        assertFalse(second.await(200, TimeUnit.MILLISECONDS))
        assertEquals(60L, writer.queuedBytes)
        sink.hold.countDown()
        assertTrue(second.await(5, TimeUnit.SECONDS))
        writer.end(null)
        assertTrue(sink.done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("w1:60", "w2:60", "end:null"), sink.calls)
    }

    @Test
    fun oneChunkBiggerThanTheBoundStillGoes() {
        val sink = FakeSink()
        val writer = LinkStreamWriter(sink, { _, _ -> }, maxQueued = 10)
        writer.write(bytes(3, 50), 0, 50)
        writer.end(null)
        assertTrue(sink.done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("w3:50", "end:null"), sink.calls)
    }

    @Test
    fun aFailedWriteDropsTheRestCancelsTheSinkAndReportsOnce() {
        val sink = FakeSink(failOnWrite = 2)
        val failed = CountDownLatch(1)
        val failures = AtomicInteger()
        val reported = AtomicReference<Pair<LinkStreamWriter, Exception>>()
        val writer = LinkStreamWriter(sink, { w, e ->
            reported.set(w to e)
            failures.incrementAndGet()
            failed.countDown()
        })
        writer.write(bytes(1, 5), 0, 5)
        writer.write(bytes(2, 5), 0, 5)
        assertTrue(failed.await(5, TimeUnit.SECONDS))
        // Later chunks and the end are dropped: the file is never finished as if whole.
        writer.write(bytes(3, 5), 0, 5)
        writer.end("abc")
        writer.cancel()
        Thread.sleep(100)
        assertEquals(listOf("w1:5", "cancel"), sink.calls)
        assertEquals(1, failures.get())
        assertTrue(reported.get().first === writer)
        assertTrue(reported.get().second is IOException)
        assertEquals(0L, writer.queuedBytes)
    }

    @Test
    fun cancelSkipsQueuedWritesAndIgnoresALaterEnd() {
        val sink = FakeSink()
        sink.hold = CountDownLatch(1)
        val writer = LinkStreamWriter(sink, { _, _ -> })
        writer.write(bytes(1, 5), 0, 5)
        assertTrue(sink.writing.await(5, TimeUnit.SECONDS))
        writer.write(bytes(2, 5), 0, 5)
        writer.write(bytes(3, 5), 0, 5)
        writer.cancel()
        writer.end("abc")
        writer.write(bytes(4, 5), 0, 5)
        sink.hold.countDown()
        assertTrue(sink.done.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        assertEquals(listOf("w1:5", "cancel"), sink.calls)
    }

    @Test
    fun cancelWakesAReaderWaitingForRoom() {
        val sink = FakeSink()
        sink.hold = CountDownLatch(1)
        val writer = LinkStreamWriter(sink, { _, _ -> }, maxQueued = 10)
        writer.write(bytes(1, 10), 0, 10)
        assertTrue(sink.writing.await(5, TimeUnit.SECONDS))
        val second = CountDownLatch(1)
        Thread {
            writer.write(bytes(2, 10), 0, 10)
            second.countDown()
        }.start()
        assertFalse(second.await(100, TimeUnit.MILLISECONDS))
        // The connection closes: the reader must not stay stuck behind the disk.
        writer.cancel()
        assertTrue(second.await(5, TimeUnit.SECONDS))
        sink.hold.countDown()
        assertTrue(sink.done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("w1:10", "cancel"), sink.calls)
    }

    @Test
    fun eachStreamHasItsOwnWriter() {
        val a = FakeSink()
        val b = FakeSink()
        a.hold = CountDownLatch(1)
        val first = LinkStreamWriter(a, { _, _ -> })
        val second = LinkStreamWriter(b, { _, _ -> })
        first.write(bytes(1, 5), 0, 5)
        assertTrue(a.writing.await(5, TimeUnit.SECONDS))
        // A stuck file does not hold up another stream.
        second.write(bytes(2, 5), 0, 5)
        second.end(null)
        assertTrue(b.done.await(5, TimeUnit.SECONDS))
        a.hold.countDown()
        first.end(null)
        assertTrue(a.done.await(5, TimeUnit.SECONDS))
        assertNotEquals(a.threads, b.threads)
    }
}
