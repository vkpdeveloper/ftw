package com.vkpdeveloper.ftw.link

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Hands a stream the computer sends to [sink] on a writer thread of the
 * stream's own, so the connection's only reader never waits for storage:
 * while a file is saved, pings, touches and requests still go through.
 *
 * At most [maxQueued] bytes wait for the writer; past that [write] blocks the
 * reader, so memory stays bounded when storage is slower than the network.
 * [end] and [cancel] never block: they run on the writer after every write
 * handed over before them. When the sink throws, the rest of the stream is
 * dropped, the sink is cancelled and [onFailed] runs, all on the writer.
 *
 * [write], [end] and [cancel] may be called from any thread; [sink] only ever
 * sees one call at a time, in order.
 */
class LinkStreamWriter(
    private val sink: LinkStreamSink,
    private val onFailed: (LinkStreamWriter, Exception) -> Unit,
    private val maxQueued: Long = MAX_QUEUED,
    private val executor: ExecutorService = newWriterThread(),
) : LinkStreamSink {
    private val lock = Object()
    /** Bytes handed over that the writer has not finished with. */
    private var queued = 0L
    /** The end or cancel was handed over; nothing more is taken. */
    private var finished = false
    /** Queued writes are skipped once the stream is cancelled or a write failed. */
    @Volatile private var cancelled = false
    @Volatile private var failed = false

    /** Bytes waiting for the writer, for tests. */
    val queuedBytes: Long get() = synchronized(lock) { queued }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val copy = bytes.copyOfRange(offset, offset + length)
        synchronized(lock) {
            while (!finished && !cancelled && !failed && queued > 0 && queued + length > maxQueued) lock.wait(1_000)
            if (finished || cancelled || failed) return
            queued += length
            executor.execute {
                try {
                    if (!cancelled && !failed) sink.write(copy, 0, copy.size)
                } catch (e: Exception) {
                    fail(e)
                } finally {
                    synchronized(lock) {
                        queued -= length
                        lock.notifyAll()
                    }
                }
            }
        }
    }

    override fun end(sha256: String?) {
        finish {
            if (failed) return@finish
            try {
                sink.end(sha256)
            } catch (e: Exception) {
                failed = true
                onFailed(this, e)
            }
        }
    }

    override fun cancel() {
        cancelled = true
        finish { if (!failed) runCatching { sink.cancel() } }
    }

    private fun finish(task: () -> Unit) {
        synchronized(lock) {
            if (finished) return
            finished = true
            lock.notifyAll()
            executor.execute(task)
            // Lets the queued work run, then the thread ends.
            executor.shutdown()
        }
    }

    /** On the writer: drops the rest of the stream and lets the sink clean up. */
    private fun fail(e: Exception) {
        if (failed) return
        failed = true
        runCatching { sink.cancel() }
        onFailed(this, e)
    }

    companion object {
        const val MAX_QUEUED = 512L * 1024

        fun newWriterThread(): ExecutorService =
            Executors.newSingleThreadExecutor { task -> Thread(task, "link-stream-write").apply { isDaemon = true } }
    }
}
