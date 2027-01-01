package com.vkpdeveloper.ftw.pausedapps

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PausedAppsStoreTest {
    private val store = PausedAppsStore(ApplicationProvider.getApplicationContext<Application>())
    private val start = 1_000_000L

    private fun at(seconds: Int) = start + seconds * 1_000L

    @Test
    fun `a paused app nobody asked for has no change ahead`() {
        store.pause("game")
        assertFalse(store.hasChangeAhead(start))
    }

    @Test
    fun `an unpause is ahead until its wait has passed`() {
        store.waitMinutes = 1
        store.pause("game")
        store.requestUnpause("game", start)
        assertTrue(store.hasChangeAhead(at(59)))

        store.applyDueChanges(at(60))
        assertEquals(emptySet<String>(), store.packages)
        assertFalse(store.hasChangeAhead(at(60)))
    }

    @Test
    fun `a shorter wait stays ahead after the countdown that held it back`() {
        store.waitMinutes = 2
        store.openMinutes = 1
        store.pause("game")
        store.request("game", start)
        store.requestWaitMinutes(1, at(150))

        assertFalse(store.hasTimerRunning(at(200)))
        assertTrue(store.hasChangeAhead(at(200)))

        store.applyDueChanges(at(270))
        assertEquals(1, store.waitMinutes)
        assertFalse(store.hasChangeAhead(at(270)))
    }
}
