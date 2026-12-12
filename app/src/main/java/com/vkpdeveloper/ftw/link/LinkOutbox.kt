package com.vkpdeveloper.ftw.link

import java.util.ArrayDeque

/**
 * What a connection's writer thread sends next, as plaintexts it encrypts in
 * the order [take] hands them out. JSON messages (replies, acks, pings) go
 * first; then live streams (screen video, mirror audio, camera), which take
 * turns among themselves; then every other stream (files), also taking turns.
 * At most [bulkCap] bytes of chunks wait here, so a big transfer neither
 * holds up replies nor piles up in memory. A JSON message about a stream that
 * still has chunks waiting (its stream.end) goes after them.
 *
 * Live streams cannot starve files: their senders drop frames once too much
 * is unacknowledged, so they only ever use part of the link.
 */
class LinkOutbox(private val bulkCap: Long = BULK_CAP) {
    class Item(val plains: List<ByteArray>, val json: Boolean, internal val bulkBytes: Int)

    private val lock = Object()
    private val control = ArrayDeque<Item>()
    private val bulk = LinkedHashMap<Int, ArrayDeque<Item>>()
    /** Streams in [bulk] whose chunks are live; they go before the others. */
    private val live = HashSet<Int>()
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
     * A [live] chunk's stream goes before streams that are not live.
     * False once closed or [cancelled].
     */
    fun putChunk(
        stream: Int,
        plain: ByteArray,
        wait: Boolean,
        live: Boolean = false,
        cancelled: () -> Boolean = { false },
    ): Boolean {
        synchronized(lock) {
            if (wait) {
                while (!closed && !cancelled() && bulkBytes >= bulkCap) lock.wait(1_000)
            }
            if (closed || cancelled()) return false
            bulk.getOrPut(stream) { ArrayDeque() }.addLast(Item(listOf(plain), json = false, bulkBytes = plain.size))
            bulkBytes += plain.size
            if (live) this.live += stream
            lock.notifyAll()
            return true
        }
    }

    /** Forgets [stream]'s queued chunks; JSON queued behind them still goes. */
    fun dropStream(stream: Int) {
        synchronized(lock) {
            live -= stream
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
            live.clear()
            bulkBytes = 0
            lock.notifyAll()
        }
    }

    private fun nextBulk(): Item? {
        while (bulk.isNotEmpty()) {
            // The first live stream in turn order, else the first stream; it then goes to the back.
            val stream = if (live.isEmpty()) bulk.keys.first() else bulk.keys.firstOrNull { it in live } ?: bulk.keys.first()
            val queue = bulk.remove(stream)!!
            val item: Item? = queue.pollFirst()
            if (queue.isNotEmpty()) bulk[stream] = queue else live -= stream
            if (item == null) continue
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
