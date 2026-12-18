package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.ScreenConsentMatch.Attempt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenConsentMatchTest {
    private class N(
        override val text: String? = null,
        override val viewId: String? = null,
        override val className: String? = null,
        override val clickable: Boolean = false,
        override val description: String? = null,
        override val enabled: Boolean = true,
        kids: List<N> = emptyList(),
    ) : ScreenConsentMatch.Node {
        override var parent: ScreenConsentMatch.Node? = null
        override val children: List<ScreenConsentMatch.Node> = kids
        init {
            kids.forEach { it.parent = this }
        }
    }

    private val warning = "When you're sharing your entire screen, anything on your screen is visible to CalmOS. " +
        "So be careful with things like passwords, payment details, messages, photos, audio and video."

    /** The OxygenOS dialog from the Nord 6: no AOSP ids, the buttons' words sit in child text views. */
    private fun oxygenDialog(start: N = N(clickable = true, className = "android.view.ViewGroup", kids = listOf(N("Share screen")))): Pair<N, N> {
        val root = N(
            className = "android.widget.FrameLayout",
            kids = listOf(
                N(
                    className = "android.widget.LinearLayout",
                    kids = listOf(
                        N("Share your screen with CalmOS?"),
                        N(className = "android.widget.Spinner", clickable = true, kids = listOf(N("Share entire screen"))),
                        N(warning),
                        N(clickable = true, className = "android.view.ViewGroup", kids = listOf(N("Cancel"))),
                        start,
                    ),
                ),
            ),
        )
        return root to start
    }

    /** AOSP Android 16's dialog: ids on the buttons and the choice. */
    private fun aospDialog(choice: String = "Share entire screen"): Pair<N, N> {
        val start = N("Share screen", viewId = "android:id/button1", clickable = true, className = "android.widget.Button")
        val root = N(
            viewId = "com.android.systemui:id/screen_share_permission_dialog",
            kids = listOf(
                N("Share your screen with CalmOS?", viewId = "com.android.systemui:id/screen_share_dialog_title"),
                N(viewId = "com.android.systemui:id/screen_share_mode_options", className = "android.widget.Spinner", clickable = true, kids = listOf(N(choice))),
                N(warning, viewId = "com.android.systemui:id/text_warning"),
                N("Cancel", viewId = "android:id/button2", clickable = true, className = "android.widget.Button"),
                start,
            ),
        )
        return root to start
    }

    @Test
    fun `the OxygenOS dialog with no ids is found and its Share screen button pressed`() {
        val (root, start) = oxygenDialog()
        assertTrue(ScreenConsentMatch.isConsentDialog(root, "CalmOS"))
        assertSame(start, ScreenConsentMatch.startButton(root))
        // Entire screen is already picked: nothing to change first.
        assertNull(ScreenConsentMatch.entireScreenPress(emptyList(), root))
    }

    @Test
    fun `a debug build's longer name still matches`() {
        val (root, _) = oxygenDialog()
        assertTrue(ScreenConsentMatch.isConsentDialog(root, "CalmOS debug"))
    }

    @Test
    fun `a Compose style button whose own node carries the words`() {
        val start = N("Share screen", clickable = true, className = "android.view.View")
        val (root, _) = oxygenDialog(start)
        assertTrue(ScreenConsentMatch.isConsentDialog(root, "CalmOS"))
        assertSame(start, ScreenConsentMatch.startButton(root))
    }

    @Test
    fun `a disabled start button is left alone`() {
        val start = N(clickable = true, enabled = false, kids = listOf(N("Share screen", enabled = false)))
        val (root, _) = oxygenDialog(start)
        assertNull(ScreenConsentMatch.startButton(root))
        assertFalse(ScreenConsentMatch.isConsentDialog(root, "CalmOS"))
    }

    @Test
    fun `the AOSP Android 16 dialog is found by its ids`() {
        val (root, start) = aospDialog()
        assertTrue(ScreenConsentMatch.isConsentDialog(root, "CalmOS"))
        assertSame(start, ScreenConsentMatch.startButton(root))
        assertNull(ScreenConsentMatch.entireScreenPress(emptyList(), root))
    }

    @Test
    fun `one app picked opens the choice first`() {
        val (root, _) = aospDialog(choice = "Share one app")
        val press = ScreenConsentMatch.entireScreenPress(emptyList(), root)
        assertEquals("com.android.systemui:id/screen_share_mode_options", press?.viewId)
    }

    @Test
    fun `the open list's entire screen item is pressed`() {
        val item = N(clickable = true, kids = listOf(N("Share entire screen")))
        val popup = N(className = "android.widget.ListView", kids = listOf(N(clickable = true, kids = listOf(N("Share one app"))), item))
        val (root, _) = aospDialog(choice = "Share one app")
        assertSame(item, ScreenConsentMatch.entireScreenPress(listOf(popup), root))
    }

    @Test
    fun `another app's share dialog and other System UI windows are never pressed`() {
        val other = N(
            kids = listOf(
                N("Share your screen with Meet?"),
                N(clickable = true, kids = listOf(N("Cancel"))),
                N(clickable = true, kids = listOf(N("Share screen"))),
            ),
        )
        assertFalse(ScreenConsentMatch.isConsentDialog(other, "CalmOS"))
        val shade = N(kids = listOf(N("Show your screen on mac?"), N("CalmOS"), N("Tap to choose")))
        assertFalse(ScreenConsentMatch.isConsentDialog(shade, "CalmOS"))
    }

    @Test
    fun `the choice of what to share is never the start button`() {
        val root = N(
            kids = listOf(
                N("Share your screen with CalmOS?"),
                N(className = "android.widget.Spinner", clickable = true, kids = listOf(N("Share"))),
                N(clickable = true, kids = listOf(N("Cancel"))),
            ),
        )
        assertNull(ScreenConsentMatch.startButton(root))
    }

    @Test
    fun `start words match whole`() {
        assertTrue(ScreenConsentMatch.isStartText(" Share screen "))
        assertTrue(ScreenConsentMatch.isStartText("START NOW"))
        assertFalse(ScreenConsentMatch.isStartText("Share entire screen"))
        assertFalse(ScreenConsentMatch.isStartText("Cancel"))
    }

    @Test
    fun `System UI's own events can't use up a share's wait`() {
        // The old counter gave up after 24 looks, events included, and stayed given up for later shares.
        val attempt = Attempt(startedAt = 0)
        repeat(500) { i -> assertTrue(attempt.mayPress(now = i.toLong())) }
        assertTrue(attempt.mayPress(now = Attempt.WAIT_MS))
        assertFalse(attempt.mayPress(now = Attempt.WAIT_MS + 1))
    }

    @Test
    fun `a press that left the dialog showing is tried again as a tap, a few times at most`() {
        val attempt = Attempt(startedAt = 0)
        assertFalse(attempt.tapInstead)
        attempt.pressed(now = 1_000)
        assertFalse(attempt.mayPress(now = 1_100))
        assertTrue(attempt.mayPress(now = 1_000 + Attempt.AGAIN_MS))
        assertTrue(attempt.tapInstead)
        attempt.pressed(now = 2_000)
        attempt.pressed(now = 3_000)
        assertFalse(attempt.mayPress(now = 10_000))
    }

    @Test
    fun `the choice is pressed at most once per pause`() {
        val attempt = Attempt(startedAt = 0)
        assertTrue(attempt.mayChoose(now = 0))
        attempt.chose(now = 0)
        assertFalse(attempt.mayChoose(now = 100))
        assertTrue(attempt.mayChoose(now = Attempt.CHOICE_MS))
    }
}
