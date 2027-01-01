package com.vkpdeveloper.ftw.link

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.link.AgentActivityRules.Doing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The "X is using your phone" notification, which has to be up, and right, for as long as an agent works. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AgentNoticesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val nm = app.getSystemService(NotificationManager::class.java)

    @Before
    fun start() = AgentNotices.showSession(app, PC, "macmini", listOf(AGENT))

    @After
    fun end() = AgentNotices.cancelSession(app, PC)

    @Test
    fun `one that says the same is left alone`() {
        val first = shown()
        assertNotNull(first)
        AgentNotices.refreshSession(app, PC)
        assertSame(first, shown())
    }

    @Test
    fun `a new action is posted`() {
        val first = shown()
        act(Doing.TAPPING)
        AgentNotices.refreshSession(app, PC)
        assertNotSame(first, shown())
        assertEquals("Tapping", text())
    }

    @Test
    fun `swiped away, the next request brings it back`() {
        nm.cancelAll()
        request()
        pass(AgentActivityRules.IDLE_MS + 50)
        assertNotNull(shown())
    }

    @Test
    fun `an update Android dropped is posted again`() {
        val first = nm.activeNotifications.single()
        act(Doing.TAPPING)
        AgentNotices.refreshSession(app, PC)
        // As after a dropped update: the phone still shows the one before it.
        nm.notify(first.tag, first.id, first.notification)
        AgentNotices.refreshSession(app, PC)
        assertEquals("Tapping", text())
    }

    @Test
    fun `the chip says Working once the last action is long enough ago, whatever else is asked meanwhile`() {
        request(Doing.TAPPING)
        pass(3_000)
        assertEquals("Tapping", chip())
        request()
        pass(AgentActivityRules.IDLE_MS + 50 - 3_000)
        assertEquals("Working", chip())
    }

    private fun shown(): Notification? = nm.activeNotifications.singleOrNull()?.notification

    private fun text() = shown()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun chip() = shown()?.extras?.getString("android.shortCriticalText")

    private fun act(doing: Doing) = AgentActivity.did(app, PC, AGENT, doing)

    private fun request(doing: Doing? = null) {
        val request = AgentActivity.requestBegan(PC)
        doing?.let(::act)
        AgentActivity.requestEnded(request)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private companion object {
        const val PC = "pc"
        const val AGENT = "Claude Code"
    }
}
