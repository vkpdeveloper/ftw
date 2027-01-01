package com.vkpdeveloper.ftw.helper

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeTime.MINUTE_MS
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeepModeSessionTest {

    private lateinit var context: Application
    private lateinit var prefs: Prefs
    private val start = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = Prefs(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
    }

    @Test
    fun `a session ends on its own at its end time`() {
        assertTrue(DeepModeManager.enable(context, "  Finish the pricing page ", 25, now = start))
        val endsAt = start + 25 * MINUTE_MS
        assertEquals(endsAt, prefs.deepModeEndsAt)
        assertEquals("Finish the pricing page", prefs.deepModeGoal)

        assertTrue(DeepModeManager.isActive(context, now = endsAt - 1))
        // Checking at or after the end time ends it, alarm or not.
        assertFalse(DeepModeManager.isActive(context, now = endsAt))
        assertFalse(prefs.deepModeActive)
        assertEquals(DeepModeTimeUp(start, endsAt, "Finish the pricing page"), DeepModeManager.timeUp(context, now = endsAt))
    }

    @Test
    fun `after process death or a reboot a late start still ends the session at its end time`() {
        // What Prefs hold when the process dies mid-session.
        prefs.deepModeActive = true
        prefs.deepModeStartedAt = start
        prefs.deepModeEndsAt = start + 50 * MINUTE_MS
        prefs.deepModeGoal = "Writing the report"

        val bootedAt = start + 80 * MINUTE_MS
        DeepModeManager.restore(context, now = bootedAt)
        assertFalse(prefs.deepModeActive)
        // Recorded as 50 minutes, not until the phone came back.
        assertEquals(start + 50 * MINUTE_MS, DeepModeManager.timeUp(context, now = bootedAt)?.endedAt)
        // An offer over an hour old is dropped on the next start.
        val muchLater = start + 111 * MINUTE_MS
        DeepModeManager.restore(context, now = muchLater)
        assertNull(DeepModeManager.timeUp(context, now = muchLater))
        assertEquals(0L, prefs.deepModeStartedAt)
    }

    @Test
    fun `a session from before lengths gets one and keeps running`() {
        prefs.deepModeActive = true
        prefs.deepModeStartedAt = start
        prefs.deepModeEndsAt = 0L

        DeepModeManager.restore(context, now = start + 5 * MINUTE_MS)
        assertTrue(prefs.deepModeActive)
        assertEquals(start + 25 * MINUTE_MS, prefs.deepModeEndsAt)
    }

    @Test
    fun `10 more minutes carries on the same session`() {
        DeepModeManager.enable(context, "Finish the pricing page", 25, now = start)
        val endsAt = start + 25 * MINUTE_MS
        assertTrue(DeepModeManager.endIfDue(context, now = endsAt))

        val choseAt = endsAt + 2 * MINUTE_MS
        assertTrue(DeepModeManager.extend(context, now = choseAt))
        assertTrue(DeepModeManager.isActive(context, now = choseAt))
        assertEquals(start, prefs.deepModeStartedAt)
        assertEquals(choseAt + 10 * MINUTE_MS, prefs.deepModeEndsAt)
        assertEquals("Finish the pricing page", prefs.deepModeGoal)
        assertNull(DeepModeManager.timeUp(context, now = choseAt))

        assertTrue(DeepModeManager.endIfDue(context, now = choseAt + 10 * MINUTE_MS))
        assertEquals(37, DeepModeManager.finishTimeUp(context))
        assertNull(DeepModeManager.timeUp(context, now = choseAt + 10 * MINUTE_MS))
        // Nothing to extend once finished.
        assertFalse(DeepModeManager.extend(context, now = choseAt + 11 * MINUTE_MS))
    }

    @Test
    fun `checks on several threads at the end time end the session once`() {
        DeepModeManager.enable(context, "Emails", 25, now = start)
        val endsAt = start + 25 * MINUTE_MS
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        val checks = List(4) {
            pool.submit(Callable {
                go.await()
                DeepModeManager.endIfDue(context, now = endsAt)
            })
        }
        go.countDown()
        assertEquals(1, checks.count { it.get(10, TimeUnit.SECONDS) })
        pool.shutdown()
    }

    @Test
    fun `ending early returns the minutes and leaves nothing behind`() {
        DeepModeManager.enable(context, "Emails", 50, now = start)
        assertEquals(12, DeepModeManager.endNow(context, "", now = start + 12 * MINUTE_MS + 30_000L))
        assertFalse(prefs.deepModeActive)
        assertNull(DeepModeManager.timeUp(context, now = start + 13 * MINUTE_MS))
        assertNull(DeepModeManager.endNow(context, now = start + 14 * MINUTE_MS))
    }

    @Test
    fun `a later save of the same session replaces it and keeps its note`() {
        val sessions = JSONArray()
        DeepModeManager.upsertSession(sessions, "s1", "e1", 25, "Pricing", "Draft done")
        DeepModeManager.upsertSession(sessions, "s2", "e2", 50, "Report", null)
        DeepModeManager.upsertSession(sessions, "s1", "e3", 35, "Pricing", null)

        assertEquals(2, sessions.length())
        val first = sessions.getJSONObject(0)
        assertEquals("e3", first.getString("endedAt"))
        assertEquals(35, first.getInt("totalMinutes"))
        assertEquals("Draft done", first.getString("description"))
        assertNotNull(sessions.getJSONObject(1).optString("goal"))
    }
}
