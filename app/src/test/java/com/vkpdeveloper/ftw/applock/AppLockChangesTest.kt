package com.vkpdeveloper.ftw.applock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockChangesTest {
    private var screenLock = true
    private val prompts = mutableListOf<Pair<String, (Boolean) -> Unit>>()
    private var toldToSetScreenLock = 0
    private var applied = 0
    private var denied = 0

    private val changes = AppLockChanges(
        hasScreenLock = { screenLock },
        authenticate = { title, onResult -> prompts += title to onResult },
        onNoScreenLock = { toldToSetScreenLock++ },
    )

    private fun ask(title: String = "Turn off App lock") = changes.ask(title, onDenied = { denied++ }) { applied++ }

    private fun answer(succeeded: Boolean) = prompts.last().second(succeeded)

    @Test
    fun `nothing changes until the prompt succeeds`() {
        ask()
        assertEquals(listOf("Turn off App lock"), prompts.map { it.first })
        assertEquals(0, applied)
        answer(true)
        assertEquals(1, applied)
        assertEquals(0, denied)
    }

    @Test
    fun `cancelling or failing changes nothing`() {
        ask()
        answer(false)
        assertEquals(0, applied)
        assertEquals(1, denied)
    }

    @Test
    fun `every change asks, even right after one succeeded`() {
        ask("Lock Gallery")
        answer(true)
        ask("Stop locking Gallery")
        assertEquals(2, prompts.size)
        assertEquals(1, applied)
        answer(false)
        assertEquals(1, applied)
    }

    @Test
    fun `no screen lock means no change and the user is told`() {
        screenLock = false
        ask("Turn on App lock")
        assertTrue(prompts.isEmpty())
        assertEquals(0, applied)
        assertEquals(1, denied)
        assertEquals(1, toldToSetScreenLock)
    }

    @Test
    fun `a second change while a prompt is up is dropped`() {
        ask("Lock Gallery")
        ask("Turn off App lock")
        assertEquals(1, prompts.size)
        assertEquals(1, denied)
        answer(true)
        // Only the change the prompt was for runs.
        assertEquals(1, applied)
    }

    @Test
    fun `a late answer after the first can't apply`() {
        ask()
        val onResult = prompts.single().second
        onResult(false)
        onResult(true)
        assertEquals(0, applied)
        assertEquals(1, denied)
    }
}
