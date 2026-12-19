package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevInspectRulesTest {
    private val w = 1080
    private val h = 2400
    private val density = 2.625f

    /**
     * A test app's window (0-5) with a system dialog over it (6-7):
     * 0 root > 1 row (taps) > 2 "Alerts", 3 its box; 4 a password field; 5 a Compose button with no id;
     * 6 the dialog's root > 7 "Allow".
     */
    private val nodes = listOf(
        AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
        AgentNode(0, 1, "LinearLayout", id = "row", click = true, focusable = true, l = 0, t = 400, r = w, b = 547),
        AgentNode(1, 2, "TextView", text = "Alerts", l = 40, t = 420, r = 700, b = 530),
        AgentNode(1, 2, "CheckBox", desc = "Alerts", id = "alerts", check = true, checked = true, click = true, l = 980, t = 440, r = 1043, b = 503),
        AgentNode(0, 1, "EditText", text = "secret", hint = "Password", id = "password", pw = true, edit = true, click = true, l = 60, t = 700, r = 1020, b = 850),
        AgentNode(0, 1, "View", text = "Save", click = true, l = 60, t = 900, r = 1020, b = 1026),
        AgentNode(-1, 0, "FrameLayout", z = -1, l = 100, t = 1500, r = 980, b = 1900),
        AgentNode(6, 1, "Button", text = "Allow", click = true, z = -1, l = 600, t = 1750, r = 900, b = 1880),
    )
    private val windows = mapOf(0 to "com.example.todo", 6 to "com.android.permissioncontroller")
    private val apps = setOf("com.example.todo")

    @Test
    fun `only the test app's own windows`() {
        assertTrue(DevInspectRules.inApps(nodes, windows, 3, apps))
        assertFalse(DevInspectRules.inApps(nodes, windows, 7, apps))
        assertEquals(6, DevInspectRules.rootOf(nodes, 7))
    }

    @Test
    fun `a tap picks the smallest element there`() {
        val shown = AgentTree.flatten(nodes, w, h)
        val box = DevInspectRules.pick(nodes, shown, 1000, 470)!!
        assertEquals(3, shown[box].raw)
        val row = DevInspectRules.pick(nodes, shown, 800, 540)!!
        assertEquals(1, shown[row].raw)
        assertNull(DevInspectRules.pick(nodes, shown, 500, 2300))
        // A view read_screen leaves out is found by its nearest listed ancestor.
        assertEquals(row, DevInspectRules.shownFor(nodes, shown, 1))
    }

    @Test
    fun `details give class, id, words, size in px and dp, flags and path`() {
        val lines = DevInspectRules.details(nodes, 3, density, emptyList())
        assertEquals(
            listOf(
                "CheckBox",
                "id: alerts",
                "description: \"Alerts\"",
                "bounds: [980,440][1043,503] px",
                "size: 63 × 63 px, 24 × 24 dp",
                "flags: clickable, enabled, checked",
                "path: FrameLayout › LinearLayout › CheckBox",
            ),
            lines,
        )
    }

    @Test
    fun `a password field says only that it is one`() {
        val lines = DevInspectRules.details(nodes, 4, density, emptyList())
        assertTrue("password field" in lines)
        assertFalse(lines.any { "secret" in it || "Password" in it })
    }

    @Test
    fun `no id points to Compose test tags, and issues follow the details`() {
        val issue = DevA11yChecks.Issue(5, DevA11yChecks.Rule.SMALL_TARGET, "View \"Save\" is 20 × 20 dp; a tap target needs at least 48 × 48 dp.")
        val lines = DevInspectRules.details(nodes, 5, density, listOf(issue))
        assertEquals(DevInspectRules.NO_ID, lines[1])
        assertEquals("Small tap target: ${issue.text}", lines.last())
        assertEquals("No id. In Compose, set testTagsAsResourceId = true to see test tags here.", DevInspectRules.NO_ID)
    }

    @Test
    fun `an outline's label is its id, else its words`() {
        assertEquals("alerts", DevInspectRules.tag(nodes[3]))
        assertEquals("\"Save\"", DevInspectRules.tag(nodes[5]))
        assertEquals("FrameLayout", DevInspectRules.tag(nodes[0]))
        assertEquals("password", DevInspectRules.tag(nodes[4]))
    }

    @Test
    fun `a long path keeps the nearest views`() {
        val deep = (0 until 12).map { AgentNode(it - 1, it, "L$it", l = 0, t = 0, r = 10, b = 10) }
        assertEquals("… › L4 › L5 › L6 › L7 › L8 › L9 › L10 › L11", DevInspectRules.path(deep, 11))
    }
}
