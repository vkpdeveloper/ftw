package com.vkpdeveloper.ftw.homeline

import android.app.Application
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppearanceConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HomeLinesTest {
    private val now = 1_000_000_000_000L
    private val all = HomeLineKind.entries.toSet()

    private fun event(id: Long, inMin: Long, lengthMin: Long = 30) =
        EventLine(id, "Event $id", now + inMin * MIN, now + (inMin + lengthMin) * MIN, "")

    private fun live(key: String, kind: HomeLineKind, status: String = "", posted: Long = now) =
        LiveLine(key, "pkg.$key", key, kind, "Title $key", status, null, null, posted)

    @Test
    fun `rides come first, then a soon event, live updates, and a later event last`() {
        val later = event(1, inMin = 120)
        val soon = event(2, inMin = 20)
        val upload = live("upload", HomeLineKind.LIVE)
        val ride = live("ride", HomeLineKind.ORDER)

        val arranged = HomeLines.arrange(listOf(later, upload, soon, ride), all, emptyMap(), now)

        assertEquals(listOf(ride, soon, upload, later), arranged)
    }

    @Test
    fun `newer live updates first, and kinds turned off never show`() {
        val old = live("old", HomeLineKind.LIVE, posted = now - 5 * MIN)
        val new = live("new", HomeLineKind.LIVE, posted = now)
        val ride = live("ride", HomeLineKind.ORDER)

        val arranged = HomeLines.arrange(listOf(old, ride, new), all - HomeLineKind.ORDER, emptyMap(), now)

        assertEquals(listOf(new, old), arranged)
    }

    @Test
    fun `not now hides an event until it ends`() {
        val dentist = event(1, inMin = 20, lengthMin = 30)
        val hidden = NotNow.hide(emptyMap(), dentist.hideKey, NotNow.untilFor(dentist, now), now)

        assertTrue(HomeLines.arrange(listOf(dentist), all, hidden, now).isEmpty())
        assertTrue(HomeLines.arrange(listOf(dentist), all, hidden, now + 49 * MIN).isEmpty())
        assertFalse(NotNow.isHidden(hidden, dentist.hideKey, dentist.end))
    }

    @Test
    fun `not now on a live update lets it back when it changes, and every hide ends on its own`() {
        val ride = live("ride", HomeLineKind.ORDER, status = "Driver arriving")
        val hidden = NotNow.hide(emptyMap(), ride.hideKey, NotNow.untilFor(ride, now), now)
        val moved = ride.copy(status = "On trip")

        assertTrue(HomeLines.arrange(listOf(ride), all, hidden, now + 60 * MIN).isEmpty())
        assertEquals(listOf(moved), HomeLines.arrange(listOf(moved), all, hidden, now))
        assertFalse(NotNow.isHidden(hidden, ride.hideKey, now + NotNow.MAX_MS))
    }

    @Test
    fun `not now drops expired entries and survives a round trip through Prefs text`() {
        val stale = mapOf("old" to now - 1)
        val hidden = NotNow.hide(stale, "new", now + MIN, now)

        assertEquals(mapOf("new" to now + MIN), NotNow.decode(NotNow.encode(hidden)))
        assertEquals(emptyMap<String, Long>(), NotNow.decode("not json"))
    }

    @Test
    fun `next event skips all-day, declined, canceled and far events and says when`() {
        fun candidate(id: Long, inMin: Long, allDay: Boolean = false, declined: Boolean = false, canceled: Boolean = false) =
            NextEvent.Candidate(id, "E$id", now + inMin * MIN, now + (inMin + 30) * MIN, allDay, declined, canceled, "")

        val picked = NextEvent.pick(
            listOf(
                candidate(1, inMin = 5, allDay = true),
                candidate(2, inMin = 10, declined = true),
                candidate(3, inMin = 15, canceled = true),
                candidate(4, inMin = 40),
                candidate(5, inMin = 90),
            ),
            now,
        )
        assertEquals(4L, picked?.eventId)
        assertNull(NextEvent.pick(listOf(candidate(6, inMin = 7 * 60)), now))

        val clock = { _: Long -> "6:00" }
        assertEquals("in 40 min", NextEvent.whenText(now + 40 * MIN, now, clock))
        assertEquals("at 6:00", NextEvent.whenText(now + 90 * MIN, now, clock))
        assertEquals("now", NextEvent.whenText(now - MIN, now, clock))
    }

    @Test
    fun `never show this kind survives config json, and old configs keep the new lines on`() {
        val off = AppConfig(appearance = AppearanceConfig(nextEvent = false, ordersAndRides = false, liveUpdates = false))
        val restored = AppConfig.fromJson(JSONObject(off.toJson().toString())).appearance

        assertFalse(restored.nextEvent)
        assertFalse(restored.ordersAndRides)
        assertFalse(restored.liveUpdates)

        val old = AppearanceConfig.fromJson(JSONObject("{\"nowPlaying\":true}"))
        assertTrue(old.nextEvent && old.ordersAndRides && old.liveUpdates)
    }

    @Test
    fun `a kept event leaves on time and the calendar is read again when it does`() {
        val standup = event(1, inMin = 3, lengthMin = 30)

        assertEquals(NextEvent.REQUERY_MS, NextEvent.requeryIn(null, now))
        assertEquals(NextEvent.REQUERY_MS, NextEvent.requeryIn(standup, now))
        // It leaves 10 min after it starts, sooner than the next regular read.
        assertEquals(3 * MIN, NextEvent.requeryIn(standup, now + 10 * MIN))
        assertTrue(NextEvent.stillShown(standup, now + 13 * MIN))
        assertFalse(NextEvent.stillShown(standup, now + 13 * MIN + 1))
    }

    private companion object {
        const val MIN = 60_000L
    }
}
