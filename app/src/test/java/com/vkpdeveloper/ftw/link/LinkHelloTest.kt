package com.vkpdeveloper.ftw.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkHelloTest {
    private val hellos = SentHellos()
    private val laptop = Any()

    @Test
    fun `the same hello goes to a computer once`() {
        assertTrue(hellos.isDue(laptop, "calls", always = false))
        assertFalse(hellos.isDue(laptop, "calls", always = false))
        assertTrue(hellos.isDue(laptop, "calls, photos", always = false))
        assertTrue(hellos.isDue(laptop, "calls", always = false))
    }

    @Test
    fun `a new session gets it whatever another one has`() {
        hellos.isDue(laptop, "calls", always = false)
        assertTrue(hellos.isDue(Any(), "calls", always = false))
    }

    @Test
    fun `one that must go goes, and counts as sent`() {
        assertTrue(hellos.isDue(laptop, "calls", always = true))
        assertTrue(hellos.isDue(laptop, "calls", always = true))
        assertFalse(hellos.isDue(laptop, "calls", always = false))
    }

    @Test
    fun `a row of taps runs once and keeps a reload any of them asked for`() = runBlocking {
        val runs = mutableListOf<Boolean>()
        val switches = SettledSwitches(this, waitMs = 1) { runs += it }
        switches.changed(reload = false)
        switches.changed(reload = true)
        // The one before is waiting by now, not just queued.
        yield()
        switches.changed(reload = false)
        settle()
        assertEquals(listOf(true), runs)

        switches.changed(reload = false)
        settle()
        assertEquals(listOf(true, false), runs)
    }

    private suspend fun CoroutineScope.settle() = coroutineContext[Job]!!.children.toList().joinAll()
}
