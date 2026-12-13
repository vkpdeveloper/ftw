package com.vkpdeveloper.ftw.link

/**
 * How much of a file may wait unacknowledged, learned from its acks; the
 * computer's core/ackwindow.ts, kept the same. To a computer whose hello
 * lists [FEATURE] (it acks every [FINE_ACK_EVERY]), a file keeps about two
 * round trips of the link's rate in flight instead of a flat 4 MB, so what
 * this phone sends beside it (acks, replies, the screen) queues behind little.
 *
 * The window is 2 x (fastest delivery rate) x (shortest round trip), within
 * [MIN_WINDOW] and [MAX_WINDOW], and [START_WINDOW] or more for the first
 * [START_ROUND_TRIPS] round trips. A round trip is the time from sending a
 * chunk to the first ack that covers it; a delivery rate is the bytes acked
 * over the last [RATE_ROUND_TRIPS] round trips. Both are the best seen on the
 * stream: a window that holds a link back sees only what it lets through, so
 * a rate measured then must not pull the window down further.
 *
 * Not thread safe: the caller holds one lock around every call. [now] is in ms.
 */
class AckWindow(private val now: () -> Double = { System.nanoTime() / 1_000_000.0 }) {
    /** Shortest round trip, ms. */
    var minRtt = Double.POSITIVE_INFINITY
        private set
    /** Smoothed round trip, ms. */
    var srtt = 0.0
        private set
    /** Fastest delivery rate, bytes per ms; 0 until known. */
    var rate = 0.0
        private set
    var starting = true
        private set

    private class Sent(val end: Long, val at: Double)
    private class Ack(val at: Double, val acked: Long)

    private var acked = 0L
    private var firstAckAt = -1.0
    /** Chunks not yet acked, oldest first. */
    private val sent = ArrayDeque<Sent>()
    /** Acks of about the last two round trips, oldest first, after the start as acking 0. */
    private val acks = ArrayList<Ack>()

    /** A chunk went out; [end] is where it ends in the stream. */
    fun onSent(end: Long) {
        val at = now()
        if (acks.isEmpty()) acks.add(Ack(at, 0))
        sent.addLast(Sent(end, at))
    }

    /** An ack came for [bytes] in total. */
    fun onAck(bytes: Long) {
        if (bytes <= acked || acks.isEmpty()) return
        val at = now()
        if (firstAckAt < 0) firstAckAt = at
        var covered: Sent? = null
        while (sent.isNotEmpty() && sent.first().end <= bytes) covered = sent.removeFirst()
        if (covered != null) {
            val rtt = maxOf(at - covered.at, 0.1)
            minRtt = minOf(minRtt, rtt)
            srtt = if (srtt > 0) srtt + (rtt - srtt) / 8 else rtt
        }
        acked = bytes
        acks.add(Ack(at, bytes))
        if (srtt <= 0) return
        // From the newest ack at least a span ago.
        val span = maxOf(RATE_ROUND_TRIPS * srtt, MIN_RATE_SPAN_MS)
        var from = acks.size - 1
        while (from >= 0 && acks[from].at > at - span) from--
        if (from < 0) return
        if (from > 64) {
            acks.subList(0, from).clear()
            from = 0
        }
        val base = acks[from]
        if (at > base.at) rate = maxOf(rate, (bytes - base.acked) / (at - base.at))
        if (starting && at - firstAckAt >= START_ROUND_TRIPS * srtt) starting = false
    }

    /** Bytes that may wait unacknowledged now. */
    fun limit(): Long {
        val bdp = if (rate > 0 && minRtt.isFinite()) rate * minRtt else 0.0
        val window = if (starting || bdp <= 0) maxOf(START_WINDOW.toDouble(), 2 * bdp) else maxOf(MIN_WINDOW.toDouble(), 2 * bdp)
        return minOf(MAX_WINDOW.toDouble(), window).toLong()
    }

    companion object {
        /** Both: streams are acked every [FINE_ACK_EVERY], and files going the other way size what they keep in flight from those acks. */
        const val FEATURE = "fineAck"
        const val FINE_ACK_EVERY = 64L * 1024
        const val MIN_WINDOW = 256L * 1024
        /** As much as a computer that does not list [FEATURE] gets. */
        const val MAX_WINDOW = 4L * 1024 * 1024
        /**
         * A link full at less than this shows its own rate straight away; on a
         * link that drops packets now and then a smaller start would only ever
         * see what the smaller window lets through, and stay small.
         */
        const val START_WINDOW = 768L * 1024
        const val START_ROUND_TRIPS = 3
        const val RATE_ROUND_TRIPS = 2
        private const val MIN_RATE_SPAN_MS = 20.0
    }
}
