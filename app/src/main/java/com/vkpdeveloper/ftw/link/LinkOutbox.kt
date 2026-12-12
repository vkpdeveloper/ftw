package com.vkpdeveloper.ftw.link

import java.util.ArrayDeque

/**
 * What a connection's writer thread sends next, as plaintexts it encrypts in
 * the order [take] hands them out. JSON messages (replies, acks, pings) go
 * first; stream chunks take turns stream by stream, and at most [bulkCap]
 * bytes of them wait here, so a big transfer neither holds up replies nor
 * piles up in memory. A JSON message about a stream that still has chunks
 * waiting (its stream.end) goes after them.
 */
class LinkOutbox(private val bulkCap: Long = BULK_CAP) {
    class Item(val plains: List<ByteArray>, val json: Boolean, internal val bulkBytes: Int)

    private val lock = Object()
    private val control = ArrayDeque<Item>()
    private val bulk = LinkedHashMap<Int, ArrayDeque<Item>>()
    private var bulkBytes = 0L
    private var closed = false

    val queuedBulkBytes: Long get() = synchronized(lock) { bulkBytes }

    /** One JSON message's frames, kept together. False once closed. */
    fun putMessage(plains: List<ByteArray>, stream: Int? = null): Boolean {
        synchronized(lock) {
            if (closed) return false
            val item = Item(plains, json = true, bulkBytes = 0)
            val queue = if (stream != null) bulk[stream] else null
            if (queue != null) queue.addLast(item) else control.addLast(item)
            lock.notifyAll()
            return true
        }
    }

    /**
     * One stream chunk. With [wait], blocks while [bulkCap] bytes are queued.
     * False once closed or [cancelled].
     */
    fun putChunk(stream: Int, plain: ByteArray, wait: Boolean, cancelled: () -> Boolean = { false }): Boolean {
        synchronized(lock) {
            if (wait) {
                while (!closed && !cancelled() && bulkBytes >= bulkCap) lock.wait(1_000)
            }
            if (closed || cancelled()) return false
            bulk.getOrPut(stream) { ArrayDeque() }.addLast(Item(listOf(plain), json = false, bulkBytes = plain.size))
            bulkBytes += plain.size
            lock.notifyAll()
            return true
        }
    }

    /** Forgets [stream]'s queued chunks; JSON queued behind them still goes. */
    fun dropStream(stream: Int) {
        synchronized(lock) {
            val queue = bulk.remove(stream) ?: return
            for (item in queue) {
                if (item.json) control.addLast(item) else bulkBytes -= item.bulkBytes
            }
            lock.notifyAll()
        }
    }

    /** The next item to write, or null when nothing waits. */
    fun poll(): Item? = synchronized(lock) { control.pollFirst() ?: nextBulk() }

    /** The next item to write, waiting for one; null once closed and nothing is left. */
    fun take(): Item? = synchronized(lock) {
        var item: Item? = null
        while (item == null && !(closed && control.isEmpty() && bulk.isEmpty())) {
            item = control.pollFirst() ?: nextBulk()
            if (item == null && !closed) lock.wait()
        }
        item
    }

    /** Wakes senders waiting for room, to recheck whether they were cancelled. */
    fun wake() {
        synchronized(lock) { lock.notifyAll() }
    }

    /** Stream chunks still queued are dropped; JSON already queued still goes out. */
    fun close() {
        synchronized(lock) {
            closed = true
            bulk.clear()
            bulkBytes = 0
            lock.notifyAll()
        }
    }

    private fun nextBulk(): Item? {
        while (bulk.isNotEmpty()) {
            val (stream, queue) = bulk.entries.first()
            bulk.remove(stream)
            val item: Item = queue.pollFirst() ?: continue
            if (queue.isNotEmpty()) bulk[stream] = queue
            bulkBytes -= item.bulkBytes
            lock.notifyAll()
            return item
        }
        return null
    }

    companion object {
        const val BULK_CAP = 512L * 1024
    }
}
