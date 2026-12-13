package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AckWindowTest {
    private class Clock(var t: Double = 0.0)

    /**
     * A file over a link of [rate] bytes per ms and [rttMs], as sendChunk sends
     * it: 60 000-byte chunks while no more than the window waits, acked every
     * 64 KB. Returns the bytes that arrived.
     */
    private fun AckWindow.feed(clock: Clock, rate: Double, rttMs: Double, ms: Double): Long {
        val end = clock.t + ms
        var sent = 0L
        var acked = 0L
        var received = 0L
        var ackedAt = 0L
        var linkFree = clock.t
        val arrivals = ArrayDeque<Pair<Double, Long>>()
        val acks = ArrayDeque<Pair<Double, Long>>()
        while (clock.t < end) {
            while (acks.isNotEmpty() && acks.first().first <= clock.t) {
                acked = acks.removeFirst().second
                onAck(acked)
            }
            while (sent - acked <= limit()) {
                linkFree = maxOf(linkFree, clock.t) + CHUNK / rate
                sent += CHUNK
                arrivals.addLast(linkFree + rttMs / 2 to sent)
                onSent(sent)
            }
            while (arrivals.isNotEmpty() && arrivals.first().first <= clock.t) {
                received = arrivals.removeFirst().second
                if (received - ackedAt >= AckWindow.FINE_ACK_EVERY) {
                    ackedAt = received
                    acks.addLast(clock.t + rttMs / 2 to received)
                }
            }
            clock.t += 0.25
        }
        return received
    }

    @Test
    fun `starts at the start window before any ack`() {
        val window = AckWindow { 0.0 }
        assertEquals(AckWindow.START_WINDOW, window.limit())
        window.onSent(60_000)
        assertEquals(AckWindow.START_WINDOW, window.limit())
    }

    @Test
    fun `grows on a fast link and keeps it full`() {
        val clock = Clock()
        val window = AckWindow { clock.t }
        // 100 MB/s, 10 ms: two round trips of it are over 2 MB.
        val received = window.feed(clock, 100_000.0, 10.0, 3_000.0)
        assertTrue(window.limit() > 2L * 1024 * 1024)
        assertTrue(window.limit() <= AckWindow.MAX_WINDOW)
        assertTrue(received / 3_000.0 > 0.9 * 100_000)
    }

    @Test
    fun `never goes past 4 MB`() {
        val clock = Clock()
        val window = AckWindow { clock.t }
        window.feed(clock, 1_000_000.0, 20.0, 2_000.0)
        assertEquals(AckWindow.MAX_WINDOW, window.limit())
    }

    @Test
    fun `stays small on a slow link`() {
        val clock = Clock()
        val window = AckWindow { clock.t }
        // 2 Mbit/s, 100 ms.
        val received = window.feed(clock, 250.0, 100.0, 20_000.0)
        assertTrue(window.limit() < 400L * 1024)
        assertTrue(window.limit() >= AckWindow.MIN_WINDOW)
        assertTrue(received / 20_000.0 > 0.9 * 250)
    }

    @Test
    fun `a slower stretch does not pull the window down`() {
        val clock = Clock()
        val window = AckWindow { clock.t }
        window.feed(clock, 2_500.0, 90.0, 10_000.0)
        val before = window.limit()
        assertTrue(before in 500L * 1024..900L * 1024)
        window.feed(clock, 500.0, 90.0, 5_000.0)
        assertEquals(before, window.limit())
    }

    @Test
    fun `acks that repeat or go back change nothing`() {
        var t = 0.0
        val window = AckWindow { t }
        window.onSent(60_000)
        window.onSent(120_000)
        t = 50.0
        window.onAck(120_000)
        val rtt = window.minRtt
        t = 60.0
        window.onAck(120_000)
        window.onAck(60_000)
        assertEquals(rtt, window.minRtt, 0.0)
    }

    private companion object {
        const val CHUNK = 60_000L
    }
}
