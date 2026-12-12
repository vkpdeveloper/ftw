package com.vkpdeveloper.ftw.link

import android.app.Application
import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareHoldTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val resumes = setOf("screen", ShareHold.FEATURE)
    private val mac = "aaaa"
    private val other = "bbbb"

    /** A fake clock: the hold reads only the times it is given. */
    private var now = 1_000_000L

    @Test
    fun `a share is held only for a computer that said it can resume`() {
        assertFalse(ShareHold().hold(mac, setOf("screen", "liveAck"), stream = 2, control = false, now = now))
        assertFalse(ShareHold().hold(mac, emptySet(), stream = 2, control = false, now = now))
        val hold = ShareHold()
        assertTrue(hold.hold(mac, resumes, stream = 2, control = false, now = now))
        assertTrue(hold.holding)
        assertEquals(mac, hold.fingerprint)
    }

    @Test
    fun `a computer with no proven key never holds a share`() {
        assertFalse(ShareHold().hold("", resumes, stream = 2, control = false, now = now))
    }

    @Test
    fun `the same computer takes its share back within the window`() {
        val hold = ShareHold(holdMs = 25_000)
        hold.hold(mac, resumes, stream = 4, control = true, now = now)
        now += 24_999
        val held = hold.resume(mac, 4, now)
        assertEquals(4, held.stream)
        assertTrue(held.control)
        assertFalse(hold.holding)
        // Once taken back, there is nothing left to take.
        assertThrows(LinkError::class.java) { hold.resume(mac, 4, now) }
    }

    @Test
    fun `another computer can't take the share, and the hold goes on for the one it waits for`() {
        val hold = ShareHold()
        hold.hold(mac, resumes, stream = 4, control = false, now = now)
        val refused = assertThrows(LinkError::class.java) { hold.resume(other, 4, now + 1_000) }
        assertEquals("not_found", refused.code)
        assertTrue(hold.holding)
        assertEquals(4, hold.resume(mac, 4, now + 2_000).stream)
    }

    @Test
    fun `a resume for another stream is refused like any other`() {
        val hold = ShareHold()
        hold.hold(mac, resumes, stream = 4, control = false, now = now)
        assertEquals("not_found", assertThrows(LinkError::class.java) { hold.resume(mac, 6, now) }.code)
        assertEquals("not_found", assertThrows(LinkError::class.java) { hold.resume(mac, null, now) }.code)
        assertTrue(hold.holding)
    }

    @Test
    fun `the hold runs out, and a resume after that is refused`() {
        val hold = ShareHold(holdMs = 25_000)
        hold.hold(mac, resumes, stream = 4, control = false, now = now)
        assertFalse(hold.expired(now + 24_999))
        assertTrue(hold.expired(now + 25_000))
        assertThrows(LinkError::class.java) { hold.resume(mac, 4, now + 25_000) }
    }

    @Test
    fun `nothing held never runs out and refuses every resume`() {
        val hold = ShareHold()
        assertFalse(hold.expired(now + 100_000))
        assertFalse(hold.otherComputer(mac))
        assertEquals(ShareHold.NOTHING, assertThrows(LinkError::class.java) { hold.resume(mac, 2, now) }.message)
    }

    @Test
    fun `another computer connecting stops the held share, the same one does not`() {
        val hold = ShareHold()
        hold.hold(mac, resumes, stream = 4, control = false, now = now)
        assertFalse(hold.otherComputer(mac))
        assertTrue(hold.otherComputer(other))
    }

    @Test
    fun `a share is held once, and cleared when it stops`() {
        val hold = ShareHold()
        assertTrue(hold.hold(mac, resumes, stream = 4, control = false, now = now))
        assertFalse(hold.hold(mac, resumes, stream = 4, control = false, now = now + 5_000))
        hold.clear()
        assertFalse(hold.holding)
        assertNull(hold.fingerprint)
        assertFalse(hold.expired(now + 100_000))
    }

    @Test
    fun `control comes back only if it was on at the drop and is still allowed`() {
        assertTrue(ShareHold.resumedControl(heldControl = true, allowedNow = true))
        assertFalse(ShareHold.resumedControl(heldControl = true, allowedNow = false))
        // Stopped on the phone before the drop: it stays off.
        assertFalse(ShareHold.resumedControl(heldControl = false, allowedNow = true))
    }

    @Test
    fun `while held the notification says it is reconnecting, with only a stop`() {
        val n = ScreenMirror.notification(app, "macmini", controlled = true, reconnecting = true)
        assertEquals("Reconnecting to macmini…", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(ScreenMirror.HOLD_TEXT, n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(listOf("Stop sharing"), n.actions.map { it.title.toString() })
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("Reconnecting to Your computer…", ScreenMirror.holdTitle(" "))
    }

    @Test
    fun `resuming goes with the phone screen switch`() {
        assertEquals("screen", LinkPermissions.accessFor(ShareHold.REQUEST)?.key)
        LinkPermissions.clear(app)
        val screen = LinkPermissions.all.first { it.key == "screen" }
        LinkPermissions.set(app, mac, screen, false)
        val hello = JSONObject().put("t", "hello").put("features", JSONArray(listOf("screen", ShareHold.FEATURE, "files")))
        val filtered = LinkPermissions.filterHello(app, mac, hello).getJSONArray("features")
        assertEquals(listOf("files"), List(filtered.length()) { filtered.getString(it) })
        assertFalse(LinkPermissions.allows(app, mac, ShareHold.REQUEST))
        LinkPermissions.forget(app, mac)
    }
}
