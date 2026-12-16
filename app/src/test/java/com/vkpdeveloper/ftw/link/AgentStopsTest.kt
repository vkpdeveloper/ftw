package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AgentStopsTest {
    private val mac = "mac"
    private val t = 1_000_000L

    @Test
    fun `every call in flight when Stop is pressed ends stopped, not only the first`() {
        val stops = AgentStops()
        val first = stops.begin(mac, "Claude", t)!!
        val second = stops.begin(mac, "Claude", t)!!
        stops.stop(mac, setOf("Claude"), t + 10)
        assertTrue(stops.endedByStop(mac, "Claude", first))
        // The second batch also ends stopped, so the computer never sends it again.
        assertTrue(stops.endedByStop(mac, "Claude", second))
        // The agent was told by its calls, so its next call goes ahead without asking.
        val next = stops.begin(mac, "Claude", t + 20)
        assertNotNull(next)
        assertFalse(stops.endedByStop(mac, "Claude", next!!))
    }

    @Test
    fun `an agent with no call in flight hears of the Stop once, on its next call`() {
        val stops = AgentStops()
        stops.stop(mac, setOf("Claude"), t)
        assertNull(stops.begin(mac, "Claude", t + 1))
        val next = stops.begin(mac, "Claude", t + 2)
        assertNotNull(next)
        assertFalse(stops.endedByStop(mac, "Claude", next!!))
    }

    @Test
    fun `a call that begins after the Stop is not ended by it`() {
        val stops = AgentStops()
        val before = stops.begin(mac, "Claude", t)!!
        stops.stop(mac, setOf("Claude", "Codex"), t + 1)
        assertNull(stops.begin(mac, "Codex", t + 2))
        val after = stops.begin(mac, "Codex", t + 3)!!
        assertTrue(stops.endedByStop(mac, "Claude", before))
        assertFalse(stops.endedByStop(mac, "Codex", after))
    }

    @Test
    fun `a second Stop keeps the word the first still owes`() {
        val stops = AgentStops()
        stops.stop(mac, setOf("Claude"), t)
        stops.stop(mac, setOf("Codex"), t + 5)
        assertNull(stops.begin(mac, "Claude", t + 6))
        assertNull(stops.begin(mac, "Codex", t + 6))
    }

    @Test
    fun `the word lapses after the notice time, and other computers are untouched`() {
        val stops = AgentStops()
        stops.stop(mac, setOf("Claude"), t)
        assertNotNull(stops.begin("pc", "Claude", t + 1))
        assertNotNull(stops.begin(mac, "Claude", t + AgentRules.STOP_NOTICE_MS))
    }

    @Test
    fun `no call misses a Stop pressed while calls begin and end on other threads`() {
        repeat(200) {
            val stops = AgentStops()
            val calls = 8
            val go = CyclicBarrier(calls + 1)
            val began = CountDownLatch(calls)
            val release = CountDownLatch(1)
            val ended = AtomicInteger()
            val missed = AtomicInteger()
            val workers = (1..calls).map {
                thread {
                    go.await()
                    val since = stops.begin(mac, "Claude", t)
                    began.countDown()
                    release.await()
                    // Every call took its look before the Stop below, so each must end stopped (or was refused at begin).
                    if (since == null || stops.endedByStop(mac, "Claude", since)) ended.incrementAndGet() else missed.incrementAndGet()
                }
            }
            go.await()
            began.await()
            stops.stop(mac, setOf("Claude"), t + 1)
            release.countDown()
            workers.forEach { it.join() }
            assertEquals(0, missed.get())
            assertEquals(calls, ended.get())
        }
    }
}
