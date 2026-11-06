package com.vkpdeveloper.ftw.actions

import android.app.Application
import androidx.work.Configuration
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ErrandsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
    }

    @Test
    fun anErrandRunsThenKeepsItsAnswerUntilRemoved() {
        val errand = Errands.start(context, "Compare the Pixel 9a and Galaxy A56")
        assertEquals(Errand.State.RUNNING, Errands.list(context).single().state)

        Errands.finish(context, errand.id, Errand.State.DONE, chatId = "chat-1")
        val done = Errands.list(context).single()
        assertEquals(Errand.State.DONE, done.state)
        assertEquals("chat-1", done.chatId)

        Errands.remove(context, errand.id)
        assertFalse(Errands.list(context).any { it.id == errand.id })
    }

    @Test
    fun onlyTheNewestTwentyAreKept() {
        val first = Errands.start(context, "errand 0")
        Thread.sleep(2)
        repeat(20) { Errands.start(context, "errand ${it + 1}"); Thread.sleep(2) }
        val kept = Errands.list(context)
        assertEquals(20, kept.size)
        assertFalse(kept.any { it.id == first.id })
        assertEquals("errand 20", kept.first().prompt)
    }
}
