package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.DevA11yChecks.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevA11yChecksTest {
    private val w = 1080
    private val h = 2400
    /** 420 dpi, as on most phones of this size: 48 dp is 126 px. */
    private val density = 2.625f

    /**
     * A sign-in screen built with views, as the phone reads it:
     * 0 root > 1 toolbar > 2 Navigate up, 3 title, 4 an overflow icon with no label (32 dp);
     * 5 a logo with no description; 6 email field (hint); 7 password field with no hint;
     * 8 Sign in; 9 a row of two "More" buttons (10, 11); 12 a list > 13 a row with "Alerts" (14)
     * and its 24 dp box (15), 16 a row cut at the list's bottom (17 "Backup"), 18 a row below the fold;
     * 19 a drawer moved off to the left but still there > 20 its "Settings".
     */
    private val signIn = listOf(
        AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
        AgentNode(0, 1, "Toolbar", id = "toolbar", l = 0, t = 63, r = w, b = 210),
        AgentNode(1, 2, "ImageButton", desc = "Navigate up", click = true, focusable = true, l = 0, t = 63, r = 147, b = 210),
        AgentNode(1, 2, "TextView", text = "Sign in", l = 168, t = 100, r = 500, b = 170),
        AgentNode(1, 2, "ImageButton", id = "overflow", click = true, focusable = true, l = 990, t = 100, r = 1074, b = 184),
        AgentNode(0, 1, "ImageView", id = "logo", l = 390, t = 300, r = 690, b = 600),
        AgentNode(0, 1, "EditText", id = "email", hint = "Email", edit = true, click = true, focusable = true, l = 60, t = 700, r = 1020, b = 850),
        AgentNode(0, 1, "EditText", id = "password", edit = true, click = true, focusable = true, pw = true, l = 60, t = 880, r = 1020, b = 1030),
        AgentNode(0, 1, "Button", text = "Sign in", id = "sign_in", click = true, focusable = true, l = 60, t = 1080, r = 1020, b = 1206),
        AgentNode(0, 1, "LinearLayout", id = "actions", l = 60, t = 1250, r = 1020, b = 1400),
        AgentNode(9, 2, "Button", text = "More", click = true, l = 60, t = 1250, r = 520, b = 1400),
        AgentNode(9, 2, "Button", text = "More", click = true, l = 560, t = 1250, r = 1020, b = 1400),
        AgentNode(0, 1, "RecyclerView", id = "list", scroll = true, l = 0, t = 1450, r = w, b = 2200),
        AgentNode(12, 2, "LinearLayout", id = "row", click = true, l = 0, t = 1450, r = w, b = 1597),
        AgentNode(13, 3, "TextView", text = "Alerts", l = 40, t = 1470, r = 700, b = 1580),
        AgentNode(13, 3, "CheckBox", desc = "Alerts", id = "alerts", check = true, click = true, l = 980, t = 1490, r = 1043, b = 1553),
        AgentNode(12, 2, "LinearLayout", id = "row", click = true, l = 0, t = 2160, r = w, b = 2200),
        AgentNode(16, 3, "TextView", text = "Backup", l = 40, t = 2165, r = 700, b = 2200),
        AgentNode(12, 2, "LinearLayout", id = "row", click = true, visible = false, l = 0, t = 2500, r = w, b = 2647),
        AgentNode(0, 1, "LinearLayout", id = "drawer", focusable = true, visible = false, l = -840, t = 0, r = 0, b = h),
        AgentNode(19, 2, "TextView", text = "Settings", click = true, visible = false, l = -800, t = 200, r = -40, b = 347),
    )

    /**
     * A screen built with Compose (no ids unless testTagsAsResourceId is on):
     * 0 root > 1 the Compose view > 2 "Inbox", 3 an icon button with nothing to say (40 dp),
     * 4 "Compose", 5 a row > 6 "Mom", 7 "See you at 3"; 8 a search field labelled by the text inside it (9).
     */
    private val compose = listOf(
        AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
        AgentNode(0, 1, "View", l = 0, t = 0, r = w, b = h),
        AgentNode(1, 2, "View", text = "Inbox", l = 40, t = 80, r = 400, b = 150),
        AgentNode(1, 2, "View", click = true, focusable = true, l = 960, t = 63, r = 1065, b = 168),
        AgentNode(1, 2, "Button", text = "Compose", click = true, l = 700, t = 2100, r = 1040, b = 2268),
        AgentNode(1, 2, "View", click = true, l = 0, t = 300, r = w, b = 500),
        AgentNode(5, 3, "View", text = "Mom", l = 40, t = 320, r = 600, b = 390),
        AgentNode(5, 3, "View", text = "See you at 3", l = 40, t = 400, r = 900, b = 470),
        AgentNode(1, 2, "EditText", edit = true, click = true, focusable = true, l = 40, t = 600, r = 1040, b = 760),
        AgentNode(8, 3, "View", text = "Search", l = 80, t = 640, r = 400, b = 720),
    )

    private fun found(issues: List<DevA11yChecks.Issue>) = issues.map { it.raw to it.rule }

    @Test
    fun `a view screen's problems, each once, in reading order`() {
        val issues = DevA11yChecks.check(signIn, w, h, density)
        assertEquals(
            listOf(
                4 to Rule.NO_LABEL,
                4 to Rule.SMALL_TARGET,
                5 to Rule.IMAGE_NO_DESC,
                7 to Rule.FIELD_NO_LABEL,
                10 to Rule.DUPLICATE_LABEL,
                19 to Rule.OFFSCREEN_FOCUS,
            ),
            found(issues),
        )
        assertEquals("ImageButton \"overflow\" is 32 × 32 dp; a tap target needs at least 48 × 48 dp.", issues[1].text)
        assertEquals("2 views side by side are all called \"More\", so a screen reader can't tell them apart. Say what each one does.", issues[4].text)
    }

    @Test
    fun `a compose screen with an unlabelled icon button`() {
        val issues = DevA11yChecks.check(compose, w, h, density)
        assertEquals(listOf(3 to Rule.NO_LABEL, 3 to Rule.SMALL_TARGET), found(issues))
        assertTrue(issues[0].text.startsWith("View can be pressed but has nothing for a screen reader to say."))
        assertEquals("View is 40 × 40 dp; a tap target needs at least 48 × 48 dp.", issues[1].text)
    }

    @Test
    fun `a small box inside a big row, and a row half scrolled in, aren't small`() {
        val issues = DevA11yChecks.check(signIn, w, h, density)
        assertFalse(issues.any { it.raw == 15 || it.raw == 16 })
    }

    @Test
    fun `only the outermost view off the screen, and never content a list scrolls to`() {
        val issues = DevA11yChecks.check(signIn, w, h, density).filter { it.rule == Rule.OFFSCREEN_FOCUS }
        assertEquals(listOf(19), issues.map { it.raw })
    }

    @Test
    fun `a view another view labels has a label`() {
        val issues = DevA11yChecks.check(signIn, w, h, density, labelled = setOf(4, 7))
        assertFalse(issues.any { it.rule == Rule.NO_LABEL || it.rule == Rule.FIELD_NO_LABEL })
        assertTrue(issues.any { it.raw == 4 && it.rule == Rule.SMALL_TARGET })
    }

    @Test
    fun `without hints from the phone the field rule is left out`() {
        val issues = DevA11yChecks.check(signIn, w, h, density, hintsKnown = false)
        assertFalse(issues.any { it.rule == Rule.FIELD_NO_LABEL })
    }

    @Test
    fun `a size just under 48 dp by rounding still passes`() {
        // 125 px at 2.625 is 47.6 dp: a 48 dp view laid out a pixel short.
        val screen = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "Button", text = "OK", click = true, l = 100, t = 100, r = 225, b = 225),
            AgentNode(0, 1, "Button", text = "Cancel", click = true, l = 300, t = 100, r = 400, b = 225),
        )
        assertEquals(listOf(2 to Rule.SMALL_TARGET), found(DevA11yChecks.check(screen, w, h, density)))
    }

    @Test
    fun `an image inside a labelled button is part of it, and a hidden view is skipped`() {
        val screen = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "LinearLayout", click = true, l = 0, t = 0, r = w, b = 200),
            AgentNode(1, 2, "ImageView", l = 20, t = 20, r = 180, b = 180),
            AgentNode(1, 2, "TextView", text = "Share", l = 200, t = 20, r = 600, b = 180),
            AgentNode(0, 1, "ImageView", visible = false, l = 0, t = 300, r = 200, b = 500),
        )
        assertEquals(emptyList<Pair<Int, Rule>>(), found(DevA11yChecks.check(screen, w, h, density)))
    }

    @Test
    fun `a password field's words are never in an issue`() {
        val screen = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "EditText", text = "hunter2", pw = true, edit = true, click = true, l = 0, t = 0, r = 60, b = 60),
        )
        val issues = DevA11yChecks.check(screen, w, h, density)
        assertTrue(issues.isNotEmpty())
        assertFalse(issues.any { "hunter2" in it.text })
    }

    @Test
    fun `issues are numbered as read_screen numbers elements`() {
        val kept = AgentTree.flatten(signIn, w, h)
        val issues = DevA11yChecks.check(signIn, w, h, density)
        val json = DevA11yChecks.issuesJson(signIn, kept, issues)
        assertEquals(issues.size, json.length())
        val overflow = kept.single { it.raw == 4 }.i
        assertEquals(overflow, json.getJSONObject(0).getInt("i"))
        assertEquals("no_label", json.getJSONObject(0).getString("rule"))
        // The logo says nothing and can't be pressed, so read_screen doesn't list it, nor anything around it.
        assertFalse(json.getJSONObject(2).has("i"))
        assertNull(DevA11yChecks.numberOf(signIn, kept, issues[2]))
        // The drawer isn't on the screen, so it has no number either.
        assertFalse(json.getJSONObject(5).has("i"))
        assertEquals(kept.single { it.raw == 10 }.i, DevA11yChecks.numberOf(signIn, kept, issues[4]))
    }

    @Test
    fun `a card's label doesn't come from a button of its own inside it`() {
        val screen = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "LinearLayout", click = true, l = 0, t = 0, r = w, b = 400),
            AgentNode(1, 2, "ImageView", l = 20, t = 20, r = 380, b = 380),
            AgentNode(1, 2, "Button", click = true, l = 600, t = 100, r = 1000, b = 300),
            AgentNode(3, 3, "TextView", text = "Buy", l = 620, t = 120, r = 980, b = 280),
        )
        val found = found(DevA11yChecks.check(screen, w, h, density))
        assertTrue(1 to Rule.NO_LABEL in found)
        assertFalse(3 to Rule.NO_LABEL in found)
    }

    @Test
    fun `a view off the screen inside a parent still on it is reported`() {
        val screen = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "LinearLayout", id = "panel", focusable = true, visible = false, l = -500, t = 0, r = 200, b = 400),
            AgentNode(1, 2, "Button", text = "Close", click = true, visible = false, l = -400, t = 100, r = -100, b = 300),
        )
        val issues = DevA11yChecks.check(screen, w, h, density).filter { it.rule == Rule.OFFSCREEN_FOCUS }
        assertEquals(listOf(2), issues.map { it.raw })
    }

    @Test
    fun `the summary line`() {
        assertEquals("No issues found on this screen.", DevA11yChecks.summary(0))
        assertEquals("1 issue on this screen", DevA11yChecks.summary(1))
        assertEquals("4 issues on this screen", DevA11yChecks.summary(4))
    }
}
