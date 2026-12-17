package com.vkpdeveloper.ftw.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingStopsTest {
    @Test
    fun aLaunchOfTheSameAppWaitsForTheStopToLand() = runBlocking {
        val stops = PendingStops()
        val order = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val stop = launch(start = CoroutineStart.LAZY) {
            gate.await()
            order += "stop"
        }
        stops.track("com.example.todo", stop)
        stop.start()
        val launchRun = async {
            stops.await("com.example.todo")
            order += "launch"
        }
        repeat(5) { yield() }
        assertTrue(stops.pending("com.example.todo"))
        assertEquals(emptyList<String>(), order)
        gate.complete(Unit)
        launchRun.await()
        assertEquals(listOf("stop", "launch"), order)
        assertFalse(stops.pending("com.example.todo"))
    }

    @Test
    fun anotherAppDoesNotWait() = runBlocking {
        val stops = PendingStops()
        val gate = CompletableDeferred<Unit>()
        val stop = launch { gate.await() }
        stops.track("com.example.todo", stop)
        stops.await("com.example.todo.beta")
        assertTrue(stops.pending("com.example.todo"))
        assertFalse(stops.pending("com.example.todo.beta"))
        gate.complete(Unit)
        stop.join()
        assertFalse(stops.pending("com.example.todo"))
    }
}
