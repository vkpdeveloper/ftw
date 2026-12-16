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
    /** The phone's clock, set by each test. */
    private var now = t
    private fun stops() = AgentStops { now }

    private fun AgentStops.beginAt(time: Long, agent: String, fingerprint: String = mac): Long? {
        now = time
        return begin(fingerprint, agent)
    }

    private fun AgentStops.stopAt(time: Long, vararg agents: String) {
        now = time
        stop(mac, agents.toSet())
    }

    @Test
    fun `every call in flight when Stop is pressed ends stopped, not only the first`() {
        val stops = stops()
        val first = stops.beginAt(t, "Claude")!!
        val second = stops.beginAt(t, "Claude")!!
        stops.stopAt(t + 10, "Claude")
        assertTrue(stops.endedByStop(mac, "Claude", first))
        // The second batch also ends stopped, so the computer never sends it again.
        assertTrue(stops.endedByStop(mac, "Claude", second))
        // The agent was told by its calls, so its next call goes ahead without asking.
        val next = stops.beginAt(t + 20, "Claude")
        assertNotNull(next)
        assertFalse(stops.endedByStop(mac, "Claude", next!!))
    }

    @Test
    fun `an agent with no call in flight hears of the Stop once, on its next call`() {
        val stops = stops()
        stops.stopAt(t, "Claude")
        assertNull(stops.beginAt(t + 1, "Claude"))
        val next = stops.beginAt(t + 2, "Claude")
        assertNotNull(next)
        assertFalse(stops.endedByStop(mac, "Claude", next!!))
    }

    @Test
    fun `a call that begins after the Stop is not ended by it`() {
        val stops = stops()
        val before = stops.beginAt(t, "Claude")!!
        stops.stopAt(t + 1, "Claude", "Codex")
        assertNull(stops.beginAt(t + 2, "Codex"))
        val after = stops.beginAt(t + 3, "Codex")!!
        assertTrue(stops.endedByStop(mac, "Claude", before))
        assertFalse(stops.endedByStop(mac, "Codex", after))
    }

    @Test
    fun `a second Stop keeps the word the first still owes`() {
        val stops = stops()
        stops.stopAt(t, "Claude")
        stops.stopAt(t + 5, "Codex")
        assertNull(stops.beginAt(t + 6, "Claude"))
        assertNull(stops.beginAt(t + 6, "Codex"))
    }

    @Test
    fun `the word lapses after the notice time, and other computers are untouched`() {
        val stops = stops()
        stops.stopAt(t, "Claude")
        assertNotNull(stops.beginAt(t + 1, "Claude", "pc"))
        assertNotNull(stops.beginAt(t + AgentRules.STOP_NOTICE_MS, "Claude"))
    }

    @Test
    fun `the notice is timed when the call takes its look, not before`() {
        // A clock that moves on at every read: a time taken before the Stop would read as before it.
        var tick = t
        val stops = AgentStops { tick++ }
        stops.stop(mac, setOf("Claude"))
        assertNull(stops.begin(mac, "Claude"))
    }

    // A deadline, so a worker that fails before it counts down fails the test instead of hanging it.
    @Test(timeout = 60_000)
    fun `no call misses a Stop pressed while calls begin and end on other threads`() {
        repeat(200) {
            val stops = stops()
            val calls = 8
            val go = CyclicBarrier(calls + 1)
            val began = CountDownLatch(calls)
            val release = CountDownLatch(1)
            val ended = AtomicInteger()
            val missed = AtomicInteger()
            val workers = (1..calls).map {
                thread {
                    go.await()
                    val since = stops.begin(mac, "Claude")
                    began.countDown()
                    release.await()
                    // Every call took its look before the Stop below, so each must end stopped (or was refused at begin).
                    if (since == null || stops.endedByStop(mac, "Claude", since)) ended.incrementAndGet() else missed.incrementAndGet()
                }
            }
            go.await()
            began.await()
            stops.stop(mac, setOf("Claude"))
            release.countDown()
            workers.forEach { it.join() }
            assertEquals(0, missed.get())
            assertEquals(calls, ended.get())
        }
    }
}
