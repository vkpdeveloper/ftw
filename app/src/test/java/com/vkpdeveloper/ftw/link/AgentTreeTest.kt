package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentTree.Field
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTreeTest {
    private val w = 1080
    private val h = 2400

    /**
     * A chat screen, in reading order:
     * 0 root (nothing to say) > 1 title "Chats", 2 list (scrolls) > 3 row (taps) > 4 "Mom", 5 "I'll send it tomorrow", 6 "9:41";
     * 7 a view off the screen; 8 a hidden view; 9 composer > 10 field "hello" (focused), 11 Send button (description only),
     * 12 password field, 13 a switch, 14 a disabled button "Pay".
     */
    private val screen = listOf(
        AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
        AgentNode(0, 1, "TextView", text = "Chats", l = 0, t = 100, r = w, b = 200),
        AgentNode(0, 1, "RecyclerView", id = "list", scroll = true, l = 0, t = 200, r = w, b = 2000),
        AgentNode(2, 2, "LinearLayout", id = "row", click = true, long = true, l = 0, t = 200, r = w, b = 400),
        AgentNode(3, 3, "TextView", text = "Mom", l = 40, t = 220, r = 600, b = 280),
        AgentNode(3, 3, "TextView", text = "I'll send it tomorrow", l = 40, t = 290, r = 900, b = 350),
        AgentNode(3, 3, "TextView", text = "9:41", l = 900, t = 220, r = 1040, b = 280),
        AgentNode(2, 2, "TextView", text = "Far below", l = 0, t = 2600, r = w, b = 2700),
        AgentNode(2, 2, "TextView", text = "Hidden", visible = false, l = 0, t = 500, r = w, b = 600),
        AgentNode(0, 1, "LinearLayout", l = 0, t = 2100, r = w, b = 2300),
        AgentNode(9, 2, "EditText", text = "hello", hint = "Message", id = "entry", edit = true, focus = true, click = true, l = 0, t = 2100, r = 900, b = 2300),
        AgentNode(9, 2, "ImageButton", desc = "Send", id = "send", click = true, l = 900, t = 2100, r = 1080, b = 2300),
        AgentNode(0, 1, "EditText", text = null, hint = "Password", edit = true, pw = true, l = 0, t = 2300, r = 500, b = 2400),
        AgentNode(0, 1, "Switch", text = "Wi-Fi", check = true, checked = true, click = true, l = 500, t = 2300, r = 800, b = 2400),
        AgentNode(0, 1, "Button", text = "Pay", click = true, enabled = false, l = 800, t = 2300, r = 1080, b = 2400),
    )

    private val kept = AgentTree.flatten(screen, w, h)

    private fun keptOf(raw: Int): Int = kept.single { it.raw == raw }.i

    @Test
    fun `an element is found again by its old words only when exactly one view shows them`() {
        assertEquals(keptOf(4), AgentTree.sameWords(screen, kept, " mom "))
        assertEquals(keptOf(11), AgentTree.sameWords(screen, kept, "Send"))
        assertNull(AgentTree.sameWords(screen, kept, "Mo"))
        assertNull(AgentTree.sameWords(screen, kept, ""))
        val twice = screen + AgentNode(0, 1, "TextView", text = "Mom", l = 0, t = 1800, r = w, b = 1900)
        assertNull(AgentTree.sameWords(twice, AgentTree.flatten(twice, w, h), "Mom"))
    }

    @Test
    fun `the only text field on screen is the one to type in`() {
        assertNull(AgentTree.onlyEditable(screen, kept))
        val one = screen.take(12)
        val oneKept = AgentTree.flatten(one, w, h)
        assertEquals(oneKept.single { it.raw == 10 }.i, AgentTree.onlyEditable(one, oneKept))
    }

    @Test
    fun `only what is on screen and says or does something is kept, numbered in reading order`() {
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 10, 11, 12, 13, 14), kept.map { it.raw })
        assertEquals(kept.indices.toList(), kept.map { it.i })
    }

    @Test
    fun `parents point to the nearest kept ancestor`() {
        val row = keptOf(3)
        assertEquals(keptOf(2), kept[row].parent)
        assertEquals(row, kept[keptOf(4)].parent)
        // The composer says nothing, so its field hangs from the root level.
        assertNull(kept[keptOf(10)].parent)
        assertEquals(0, kept[keptOf(10)].depth)
        assertEquals(2, kept[keptOf(4)].depth)
    }

    @Test
    fun `all keeps every view on the screen but never one off it`() {
        val all = AgentTree.flatten(screen, w, h, all = true)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 9, 10, 11, 12, 13, 14), all.map { it.raw })
    }

    @Test
    fun `boxes are cut to the screen`() {
        val tall = listOf(AgentNode(-1, 0, "TextView", text = "x", l = -20, t = 2300, r = 1200, b = 2600))
        val k = AgentTree.flatten(tall, w, h).single()
        assertEquals(listOf(0, 2300, 1080, 2400), listOf(k.l, k.t, k.r, k.b))
    }

    @Test
    fun `the cap keeps the first views`() {
        val many = List(700) { AgentNode(-1, 0, "TextView", text = "n$it", l = 0, t = 0, r = 10, b = 10) }
        assertEquals(AgentTree.MAX_NODES, AgentTree.flatten(many, w, h).size)
    }

    @Test
    fun `a node goes on the wire with only what it has`() {
        val pw = AgentTree.nodeJson(screen[12], kept[keptOf(12)])
        assertTrue(pw.getBoolean("pw"))
        assertFalse(pw.has("text"))
        assertEquals("Password", pw.getString("hint"))
        val sw = AgentTree.nodeJson(screen[13], kept[keptOf(13)])
        assertTrue(sw.getBoolean("check"))
        assertTrue(sw.getBoolean("checked"))
        val pay = AgentTree.nodeJson(screen[14], kept[keptOf(14)])
        assertTrue(pay.getBoolean("dis"))
        val send = AgentTree.nodeJson(screen[11], kept[keptOf(11)])
        assertEquals("Send", send.getString("desc"))
        assertEquals("send", send.getString("id"))
        assertEquals(listOf(900, 2100, 1080, 2300), List(4) { send.getJSONArray("b").getInt(it) })
        assertFalse(send.has("long"))
        assertFalse(send.has("parent"))
        val mom = AgentTree.nodeJson(screen[4], kept[keptOf(4)])
        assertEquals(keptOf(3), mom.getInt("parent"))
        assertEquals(2, mom.getInt("depth"))
    }

    @Test
    fun `a password field's text never reaches the wire even if it was read`() {
        val leaked = AgentNode(-1, 0, "EditText", text = "hunter2", desc = "hunter2", edit = true, pw = true, l = 0, t = 0, r = 10, b = 10)
        val json = AgentTree.nodeJson(leaked, AgentTree.flatten(listOf(leaked), w, h).single())
        assertFalse(json.has("text"))
        assertFalse(json.has("desc"))
    }

    @Test
    fun `find prefers an exact match, then something to press, then reading order`() {
        assertEquals(keptOf(11), AgentTree.find(screen, kept, "send", Field.TEXT)?.i)
        assertEquals(keptOf(5), AgentTree.find(screen, kept, "send it", Field.TEXT)?.i)
        assertEquals(keptOf(4), AgentTree.find(screen, kept, "MOM", Field.TEXT)?.i)
        assertEquals(keptOf(10), AgentTree.find(screen, kept, "message", Field.TEXT)?.i)
        assertEquals(keptOf(11), AgentTree.find(screen, kept, "send", Field.ID)?.i)
        assertNull(AgentTree.find(screen, kept, "send it", Field.DESC))
        assertNull(AgentTree.find(screen, kept, "nothing like it", Field.TEXT))
        assertNull(AgentTree.find(screen, kept, "  ", Field.TEXT))
    }

    @Test
    fun `words find an element by its id when no element shows them`() {
        val nodes = listOf(
            AgentNode(-1, 0, "TextView", text = "12+3", id = "formula", l = 0, t = 0, r = 100, b = 50),
            AgentNode(-1, 0, "View", desc = "Search", id = "floating-toolbar.search-button", click = true, l = 0, t = 60, r = 100, b = 110),
            AgentNode(-1, 0, "Button", text = "Formula", click = true, l = 0, t = 120, r = 100, b = 170),
        )
        val k = AgentTree.flatten(nodes, w, h)
        assertEquals(1, AgentTree.find(nodes, k, "floating-toolbar.search-button", Field.TEXT)?.i)
        assertEquals(1, AgentTree.find(nodes, k, "search-button", Field.TEXT)?.i)
        // Words come first: "formula" is the button that shows it, not the id.
        assertEquals(2, AgentTree.find(nodes, k, "formula", Field.TEXT)?.i)
        assertNull(AgentTree.find(nodes, k, "formula", Field.DESC))
    }

    @Test
    fun `typing prefers a text field among matches`() {
        val nodes = listOf(
            AgentNode(-1, 0, "TextView", text = "Name", l = 0, t = 0, r = 100, b = 50),
            AgentNode(-1, 0, "EditText", hint = "Name", edit = true, l = 0, t = 60, r = 100, b = 110),
        )
        val k = AgentTree.flatten(nodes, w, h)
        assertEquals(0, AgentTree.find(nodes, k, "name", Field.TEXT)?.i)
        assertEquals(1, AgentTree.find(nodes, k, "name", Field.TEXT, preferEdit = true)?.i)
    }

    @Test
    fun `a press on a label lands on what holds it`() {
        assertEquals(keptOf(3), AgentTree.pressable(screen, kept, keptOf(4)))
        assertEquals(keptOf(3), AgentTree.pressable(screen, kept, keptOf(4), long = true))
        assertEquals(keptOf(11), AgentTree.pressable(screen, kept, keptOf(11)))
        assertNull(AgentTree.pressable(screen, kept, keptOf(1)))
    }

    @Test
    fun `a chat row's preview never makes it a send button`() {
        val (rowTexts, rowIds) = AgentTree.labels(screen, kept, keptOf(3))
        assertFalse(AgentRules.isSend(rowTexts, rowIds))
        val (sendTexts, sendIds) = AgentTree.labels(screen, kept, keptOf(11))
        assertTrue(AgentRules.isSend(sendTexts, sendIds))
    }

    @Test
    fun `a button's own label inside it counts`() {
        val nodes = listOf(
            AgentNode(-1, 0, "FrameLayout", click = true, l = 0, t = 0, r = 300, b = 100),
            AgentNode(0, 1, "ImageView", l = 0, t = 0, r = 50, b = 100),
            AgentNode(0, 1, "TextView", text = "Place order", l = 50, t = 0, r = 250, b = 100),
            AgentNode(0, 1, "TextView", text = "₹1,299", l = 250, t = 0, r = 300, b = 100),
        )
        val k = AgentTree.flatten(nodes, w, h)
        val (texts, ids) = AgentTree.labels(nodes, k, 0)
        assertEquals(AgentRules.Step.MONEY, AgentRules.pressStep("com.shop", texts, ids))
        assertEquals("Place order", AgentTree.label(nodes, k, 0))
    }

    @Test
    fun `a point lands on the deepest thing to press there, on the window on top`() {
        assertEquals(keptOf(11), AgentTree.hit(screen, kept, 1000, 2200))
        assertEquals(keptOf(3), AgentTree.hit(screen, kept, 300, 250))
        assertEquals(keptOf(1), AgentTree.hit(screen, kept, 300, 150))
        val withDialog = screen + listOf(
            AgentNode(-1, 0, "FrameLayout", l = 100, t = 200, r = 980, b = 800, z = -1),
            AgentNode(15, 1, "Button", text = "OK", click = true, l = 100, t = 200, r = 980, b = 400, z = -1),
        )
        val k = AgentTree.flatten(withDialog, w, h)
        assertEquals(k.single { it.raw == 16 }.i, AgentTree.hit(withDialog, k, 300, 250))
    }

    @Test
    fun `scrolling finds the list around an element, else the biggest one`() {
        assertEquals(keptOf(2), AgentTree.scrollable(screen, kept, keptOf(4)))
        assertEquals(keptOf(2), AgentTree.scrollable(screen, kept, null))
        assertEquals(keptOf(2), AgentTree.scrollableAt(screen, kept, 500, 1000))
        assertNull(AgentTree.scrollableAt(screen, kept, 500, 2200))
    }

    @Test
    fun `typing goes to the field inside an element`() {
        val nodes = listOf(
            AgentNode(-1, 0, "TextInputLayout", hint = "Email", l = 0, t = 0, r = 500, b = 100),
            AgentNode(0, 1, "EditText", edit = true, text = "a@b.c", l = 0, t = 20, r = 500, b = 100),
        )
        val k = AgentTree.flatten(nodes, w, h)
        assertEquals(1, AgentTree.editableIn(nodes, k, 0))
        assertEquals(keptOf(10), AgentTree.editableIn(screen, kept, keptOf(10)))
        assertNull(AgentTree.editableIn(screen, kept, keptOf(3)))
    }

    @Test
    fun `the draft is the focused field's text`() {
        assertEquals("hello", AgentTree.draft(screen, kept))
    }

    @Test
    fun `a field in a SearchView counts as search`() {
        val nodes = listOf(
            AgentNode(-1, 0, "SearchView", l = 0, t = 0, r = 500, b = 100),
            AgentNode(0, 1, "LinearLayout", l = 0, t = 0, r = 500, b = 100),
            AgentNode(1, 2, "SearchAutoComplete", edit = true, l = 0, t = 0, r = 500, b = 100),
        )
        assertTrue(AgentTree.inSearchView(nodes, 2))
        assertFalse(AgentTree.inSearchView(screen, 10))
    }

    @Test
    fun `an element is found again only when exactly one view is it`() {
        val moved = screen.toMutableList().apply { this[11] = this[11].copy(t = 1900, b = 2100) }
        val movedKept = AgentTree.flatten(moved, w, h)
        assertEquals(movedKept.single { it.raw == 11 }.i, AgentTree.relocate(screen[11], moved, movedKept))
        val twice = screen + listOf(AgentNode(-1, 0, "ImageButton", desc = "Send", id = "send", click = true, l = 0, t = 0, r = 100, b = 100))
        assertNull(AgentTree.relocate(screen[11], twice, AgentTree.flatten(twice, w, h)))
        // Nothing to know the row by but where it was.
        val bare = AgentNode(-1, 0, "View", click = true, l = 0, t = 0, r = 100, b = 100)
        assertNull(AgentTree.relocate(bare, listOf(bare), AgentTree.flatten(listOf(bare), w, h)))
    }

    @Test
    fun `a field known only by its hint is found again after the keyboard moved it`() {
        // A Flutter login screen: the phone number field has a hint and nothing else.
        val field = AgentNode(-1, 0, "EditText", hint = "Phone number", edit = true, click = true, l = 0, t = 1200, r = w, b = 1350)
        val moved = listOf(field.copy(t = 600, b = 750))
        val movedKept = AgentTree.flatten(moved, w, h)
        assertTrue(AgentTree.labeled(field))
        assertEquals(movedKept.single().i, AgentTree.relocate(field, moved, movedKept))
        assertFalse(AgentTree.same(field, field.copy(hint = "Email")))
        assertEquals(movedKept.single().i, AgentTree.sameWords(moved, movedKept, "phone number"))
    }

    @Test
    fun `an id given as words finds its view when no view shows those words`() {
        assertEquals(keptOf(10), AgentTree.find(screen, kept, "entry", Field.TEXT)?.i)
        // Words shown on screen still win over an id.
        val both = screen + AgentNode(0, 1, "TextView", text = "entry fee", l = 0, t = 1800, r = w, b = 1900)
        val bothKept = AgentTree.flatten(both, w, h)
        assertEquals(bothKept.single { it.raw == 15 }.i, AgentTree.find(both, bothKept, "entry", Field.TEXT)?.i)
        assertNull(AgentTree.find(screen, kept, "entry", Field.DESC))
    }

    @Test
    fun `a view is the same while its words are, and a bare one while it stays put`() {
        assertTrue(AgentTree.same(screen[11], screen[11].copy(t = 10)))
        assertFalse(AgentTree.same(screen[4], screen[4].copy(text = "Dad")))
        assertTrue(AgentTree.same(screen[10], screen[10].copy(text = "hello there")))
        val bare = AgentNode(-1, 0, "View", click = true, l = 0, t = 0, r = 100, b = 100)
        assertTrue(AgentTree.same(bare, bare.copy()))
        assertFalse(AgentTree.same(bare, bare.copy(t = 200, b = 300)))
    }

    @Test
    fun `windows, the app in front first, what is over it, never the bars or the keyboard`() {
        val app = AgentWindow(AgentWindow.Kind.APP, active = true, layer = 1, l = 0, t = 0, r = w, b = h)
        val status = AgentWindow(AgentWindow.Kind.SYSTEM, active = false, layer = 5, l = 0, t = 0, r = w, b = 80)
        val nav = AgentWindow(AgentWindow.Kind.SYSTEM, active = false, layer = 5, l = 0, t = 2280, r = w, b = h)
        val keyboard = AgentWindow(AgentWindow.Kind.KEYBOARD, active = false, layer = 4, l = 0, t = 1500, r = w, b = h)
        val dialog = AgentWindow(AgentWindow.Kind.SYSTEM, active = false, layer = 6, l = 100, t = 800, r = 980, b = 1600)
        val overlay = AgentWindow(AgentWindow.Kind.OVERLAY, active = false, layer = 9, l = 0, t = 0, r = 1, b = 1)
        val under = AgentWindow(AgentWindow.Kind.APP, active = false, layer = 0, l = 0, t = 0, r = w, b = h)
        val picked = AgentTree.pickWindows(listOf(status, under, app, nav, keyboard, dialog, overlay), w, h)
        assertEquals(listOf(2, 5), picked.map { it.index })
        assertEquals(listOf(1, 0), picked.map { it.z })
    }

    @Test
    fun `split screen keeps the app beside the one in front`() {
        val top = AgentWindow(AgentWindow.Kind.APP, active = true, layer = 2, l = 0, t = 0, r = w, b = 1190)
        val bottom = AgentWindow(AgentWindow.Kind.APP, active = false, layer = 1, l = 0, t = 1210, r = w, b = h)
        val divider = AgentWindow(AgentWindow.Kind.DIVIDER, active = false, layer = 3, l = 0, t = 1190, r = w, b = 1210)
        assertEquals(listOf(0, 1), AgentTree.pickWindows(listOf(top, bottom, divider), w, h).map { it.index })
    }

    @Test
    fun `with no active window, windows go top first`() {
        val a = AgentWindow(AgentWindow.Kind.APP, active = false, layer = 1, l = 0, t = 0, r = w, b = h)
        val b = AgentWindow(AgentWindow.Kind.SYSTEM, active = false, layer = 3, l = 0, t = 0, r = w, b = h)
        assertEquals(listOf(1, 0), AgentTree.pickWindows(listOf(a, b), w, h).map { it.index })
    }

    @Test
    fun `a side navigation bar in landscape is a bar too`() {
        assertTrue(AgentTree.isBar(AgentWindow(AgentWindow.Kind.SYSTEM, false, 1, 2280, 0, 2400, 1080), 2400, 1080))
        assertFalse(AgentTree.isBar(AgentWindow(AgentWindow.Kind.SYSTEM, false, 1, 100, 800, 980, 1600), w, h))
    }

    @Test
    fun `class names and ids are shortened`() {
        assertEquals("Button", AgentTree.shortClass("android.widget.Button"))
        assertEquals("Inner", AgentTree.shortClass("com.app.Outer\$Inner"))
        assertEquals("View", AgentTree.shortClass(null))
        assertEquals("send", AgentTree.shortId("com.whatsapp:id/send"))
        assertEquals("compose_tag", AgentTree.shortId("compose_tag"))
        assertNull(AgentTree.shortId(" "))
    }

    @Test
    fun `screenshots scale down to fit, never up`() {
        assertEquals(576 to 1280, AgentTree.fit(1080, 2400, 1280))
        assertEquals(1080 to 2400, AgentTree.fit(1080, 2400, 4096))
        assertEquals(1280 to 576, AgentTree.fit(2400, 1080, 1280))
    }

    @Test
    fun `a scroll swipe moves the finger against the direction, away from the edges`() {
        val down = AgentTree.scrollSwipe(0, 0, w, h, w, h, "down", half = false)
        assertTrue(down[1] > down[3])
        assertEquals(down[0], down[2])
        assertTrue(down.all { it >= 0 })
        assertTrue(down[1] <= h * 90 / 100 && down[3] >= h * 10 / 100)
        val up = AgentTree.scrollSwipe(0, 200, w, 2000, w, h, "up", half = true)
        assertTrue(up[1] < up[3])
        assertTrue(up[3] - up[1] < down[1] - down[3])
        val right = AgentTree.scrollSwipe(0, 1000, w, 1300, w, h, "right", half = false)
        assertTrue(right[0] > right[2])
        assertEquals(right[1], right[3])
        assertTrue(right[2] >= w * 8 / 100)
        val left = AgentTree.scrollSwipe(0, 1000, w, 1300, w, h, "left", half = false)
        assertArrayEquals(intArrayOf(right[2], right[1], right[0], right[3]), left)
    }

    @Test
    fun `the screen reply names the app and leaves out a title that only repeats it`() {
        val json = AgentTree.screenJson("com.chat", "Chat", "Chat", w, h, 0, true, screen, kept, 7)
        assertEquals("com.chat", json.getString("pkg"))
        assertFalse(json.has("activity"))
        assertTrue(json.getBoolean("keyboard"))
        assertEquals(7, json.getInt("snap"))
        assertEquals(kept.size, json.getJSONArray("nodes").length())
        assertEquals("Inbox", AgentTree.screenJson("com.chat", "Chat", "Inbox", w, h, 90, false, screen, kept, 1).getString("activity"))
    }

    @Test
    fun `pickers and sliders say their range, and set finds them around an element`() {
        val timer = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "NumberPicker", id = "minutes", scroll = true, pick = AgentTree.isPicker("NumberPicker", true, false), l = 100, t = 800, r = 400, b = 1400),
            AgentNode(1, 2, "EditText", text = "05", edit = true, l = 100, t = 1000, r = 400, b = 1200),
            AgentNode(0, 1, "SeekBar", rng = AgentRange(0f, 100f, 40f), l = 0, t = 1600, r = w, b = 1700),
            AgentNode(0, 1, "TextView", text = "Seconds", l = 500, t = 800, r = 900, b = 900),
        )
        val kept = AgentTree.flatten(timer, w, h)
        fun at(raw: Int) = kept.single { it.raw == raw }.i
        val picker = AgentTree.nodeJson(timer[1], kept[at(1)])
        assertTrue(picker.getBoolean("pick"))
        assertFalse(picker.has("rng"))
        val slider = AgentTree.nodeJson(timer[3], kept[at(3)])
        assertEquals("[0,100,40]", slider.getJSONArray("rng").toString())
        assertFalse(slider.has("pick"))
        assertTrue(AgentTree.isPicker("WheelView", false, false))
        assertTrue(AgentTree.isPicker("RecyclerView", true, true))
        assertFalse(AgentTree.isPicker("RecyclerView", true, false))
        assertEquals(at(1), AgentTree.pickerFor(timer, kept, at(2)))
        assertEquals(at(1), AgentTree.pickerFor(timer, kept, at(1)))
        assertTrue(AgentTree.within(kept, at(2), at(1)))
        assertEquals(at(3), AgentTree.ranged(timer, kept, at(3)))
        assertNull(AgentTree.ranged(timer, kept, at(4)))
        assertNull(AgentTree.pickerFor(timer, kept, at(4)))
        assertEquals(at(2), AgentTree.settableAt(timer, kept, 200, 1100))
    }

    @Test
    fun `a value that changed in place is the same element, but a row that changed is not`() {
        val minutes = AgentNode(0, 1, "TextView", text = "05", id = "value", l = 100, t = 1000, r = 400, b = 1200)
        assertTrue(AgentTree.sameValueView(minutes, minutes.copy(text = "06"), inPicker = true))
        assertFalse(AgentTree.sameValueView(minutes, minutes.copy(text = "06", t = 1010), inPicker = true))
        // A plain label outside any picker may be a reused list row: changed words are another item.
        val name = AgentNode(3, 3, "TextView", text = "Mom", l = 40, t = 220, r = 600, b = 280)
        assertFalse(AgentTree.sameValueView(name, name.copy(text = "Dad")))
        val row = AgentNode(2, 2, "LinearLayout", id = "row", text = "Mom", click = true, l = 0, t = 200, r = w, b = 400)
        assertFalse(AgentTree.sameValueView(row, row.copy(text = "Dad")))
        val wheel = row.copy(pick = true)
        assertTrue(AgentTree.sameValueView(wheel, wheel.copy(text = "Dad")))
    }

    @Test
    fun `only a picker or range around a view lets its words change, not one inside it`() {
        val list = listOf(
            AgentNode(-1, 0, "FrameLayout", l = 0, t = 0, r = w, b = h),
            AgentNode(0, 1, "LinearLayout", id = "row", text = "Mom", click = true, l = 0, t = 200, r = w, b = 400),
            AgentNode(1, 2, "SeekBar", rng = AgentRange(0f, 100f, 40f), l = 600, t = 250, r = 1000, b = 350),
            AgentNode(0, 1, "NumberPicker", id = "minutes", scroll = true, pick = true, l = 100, t = 800, r = 400, b = 1400),
            AgentNode(3, 2, "TextView", text = "05", id = "value", l = 100, t = 1000, r = 400, b = 1200),
        )
        val kept = AgentTree.flatten(list, w, h)
        fun at(raw: Int) = kept.single { it.raw == raw }.i
        // A row that holds a slider is still a row: its label must not change.
        assertFalse(AgentTree.insidePicker(list, kept, at(1)))
        assertTrue(AgentTree.insidePicker(list, kept, at(2)))
        // The value inside a picker may change in place.
        assertTrue(AgentTree.insidePicker(list, kept, at(4)))
        assertTrue(AgentTree.insidePicker(list, kept, at(3)))
    }

    @Test
    fun typingFieldNeverTakesAFieldThatKeptItsFocus() {
        // Field A had focus and kept it after the click on B: type in B, not A.
        assertEquals("B", AgentTree.typingField("B", before = "A", now = "A", nowEditable = true))
        // Focus moved to B, or to a new editor the click opened (a browser's address bar).
        assertEquals("B", AgentTree.typingField("B", before = "A", now = "B", nowEditable = true))
        assertEquals("editor", AgentTree.typingField("bar", before = null, now = "editor", nowEditable = true))
        assertEquals("editor", AgentTree.typingField("bar", before = "A", now = "editor", nowEditable = true))
        // Focus went somewhere that takes no text, or nowhere.
        assertEquals("B", AgentTree.typingField("B", before = "A", now = "button", nowEditable = false))
        assertEquals("B", AgentTree.typingField("B", before = null, now = null, nowEditable = false))
    }
}
