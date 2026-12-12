package com.vkpdeveloper.ftw.link

import android.app.Application
import android.view.KeyEvent
import com.vkpdeveloper.ftw.link.LinkTyping.By
import com.vkpdeveloper.ftw.link.LinkTyping.CTRL
import com.vkpdeveloper.ftw.link.LinkTyping.Op
import com.vkpdeveloper.ftw.link.LinkTyping.SHIFT
import com.vkpdeveloper.ftw.link.LinkTyping.Stroke
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkTypingTest {
    private fun ops(vararg parts: JSONObject) = JSONArray().apply { parts.forEach { put(it) } }

    private fun press(code: Int, meta: Int = 0) = listOf(Stroke(true, code, meta), Stroke(false, code, meta))

    private val shiftDown = Stroke(true, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT)
    private val shiftUp = Stroke(false, KeyEvent.KEYCODE_SHIFT_LEFT, 0)

    @Test
    fun `text and keys come back in the order they were typed`() {
        val parsed = LinkTyping.parse(
            ops(
                JSONObject().put("text", "नमस्ते 👋🏽"),
                JSONObject().put("key", "backspace").put("count", 3),
                JSONObject().put("text", "é").put("replace", 1),
                JSONObject().put("key", "left").put("shift", true).put("by", "word"),
            ),
        )
        assertEquals(
            listOf(
                Op.Text("नमस्ते 👋🏽"),
                Op.Key("backspace", count = 3),
                Op.Text("é", replace = 1),
                Op.Key("left", shift = true, by = By.WORD),
            ),
            parsed,
        )
    }

    @Test
    fun `text keeps every code unit, combining marks and emoji included`() {
        val text = "é क्षि 👨‍👩‍👧"
        assertEquals(Op.Text(text), LinkTyping.parse(ops(JSONObject().put("text", text))).single())
    }

    @Test
    fun `counts and take backs stay within bounds`() {
        val parsed = LinkTyping.parse(
            ops(
                JSONObject().put("key", "right").put("count", 100_000),
                JSONObject().put("key", "right").put("count", -4),
                JSONObject().put("text", "x").put("replace", 9_999),
            ),
        )
        assertEquals(LinkTyping.MAX_COUNT, (parsed[0] as Op.Key).count)
        assertEquals(1, (parsed[1] as Op.Key).count)
        assertEquals(LinkTyping.MAX_REPLACE, (parsed[2] as Op.Text).replace)
    }

    @Test
    fun `unknown keys and units are refused as unsupported, too much as failed`() {
        val key = assertThrows(LinkError::class.java) { LinkTyping.parse(ops(JSONObject().put("key", "power"))) }
        assertEquals("unsupported", key.code)
        val by = assertThrows(LinkError::class.java) { LinkTyping.parse(ops(JSONObject().put("key", "left").put("by", "page"))) }
        assertEquals("unsupported", by.code)
        val many = JSONArray().apply { repeat(LinkTyping.MAX_OPS + 1) { put(JSONObject().put("text", "a")) } }
        assertEquals("failed", assertThrows(LinkError::class.java) { LinkTyping.parse(many) }.code)
        val long = ops(*Array(6) { JSONObject().put("text", "a".repeat(LinkControl.MAX_TEXT)) })
        assertEquals("failed", assertThrows(LinkError::class.java) { LinkTyping.parse(long) }.code)
        assertTrue(LinkTyping.parse(null).isEmpty())
    }

    @Test
    fun `a held key presses once per repeat`() {
        val strokes = LinkTyping.strokes(Op.Key("backspace", count = 3))
        assertEquals(List(3) { press(KeyEvent.KEYCODE_DEL) }.flatten(), strokes)
    }

    @Test
    fun `shift is held around the keys it selects with`() {
        val strokes = LinkTyping.strokes(Op.Key("right", shift = true, count = 2))
        assertEquals(
            listOf(shiftDown) + press(KeyEvent.KEYCODE_DPAD_RIGHT, SHIFT) + press(KeyEvent.KEYCODE_DPAD_RIGHT, SHIFT) + shiftUp,
            strokes,
        )
    }

    @Test
    fun `words move and delete with ctrl, the ends of the text with ctrl home and end`() {
        assertEquals(press(KeyEvent.KEYCODE_DPAD_LEFT, CTRL), LinkTyping.strokes(Op.Key("left", by = By.WORD)))
        assertEquals(press(KeyEvent.KEYCODE_DEL, CTRL), LinkTyping.strokes(Op.Key("backspace", by = By.WORD)))
        assertEquals(press(KeyEvent.KEYCODE_FORWARD_DEL, CTRL), LinkTyping.strokes(Op.Key("delete", by = By.WORD)))
        assertEquals(
            listOf(shiftDown) + press(KeyEvent.KEYCODE_MOVE_END, CTRL or SHIFT) + shiftUp,
            LinkTyping.strokes(Op.Key("end", shift = true, by = By.DOC)),
        )
        // A word up or down is just up or down.
        assertEquals(press(KeyEvent.KEYCODE_DPAD_UP), LinkTyping.strokes(Op.Key("up", by = By.WORD)))
    }

    @Test
    fun `deleting to the line's start selects to it, then deletes`() {
        assertEquals(
            listOf(shiftDown) + press(KeyEvent.KEYCODE_MOVE_HOME, SHIFT) + shiftUp + press(KeyEvent.KEYCODE_DEL),
            LinkTyping.strokes(Op.Key("backspace", by = By.LINE)),
        )
        assertEquals(
            listOf(shiftDown) + press(KeyEvent.KEYCODE_MOVE_END, SHIFT) + shiftUp + press(KeyEvent.KEYCODE_FORWARD_DEL),
            LinkTyping.strokes(Op.Key("delete", by = By.LINE)),
        )
    }

    @Test
    fun `undo and redo are the field's own shortcuts`() {
        assertEquals(press(KeyEvent.KEYCODE_Z, CTRL), LinkTyping.strokes(Op.Key("undo")))
        assertEquals(press(KeyEvent.KEYCODE_Z, CTRL or SHIFT), LinkTyping.strokes(Op.Key("redo")))
        assertEquals(List(2) { press(KeyEvent.KEYCODE_Z, CTRL) }.flatten(), LinkTyping.strokes(Op.Key("undo", count = 2)))
    }

    @Test
    fun `select all, copy and cut use the field's menu`() {
        for (key in listOf("select_all", "copy", "cut")) {
            assertNull(LinkTyping.strokes(Op.Key(key)))
        }
        assertEquals(android.R.id.selectAll, LinkTyping.menuAction("select_all"))
        assertNull(LinkTyping.menuAction("enter"))
    }

    @Test
    fun `every key a computer may send has a key code or a menu action`() {
        for (key in LinkTyping.KEYS) {
            val known = key in setOf("undo", "redo") || LinkTyping.code(key) != null || LinkTyping.menuAction(key) != null
            assertTrue(key, known)
        }
        assertTrue(LinkTyping.REQUEST in LinkControl.REQUESTS)
    }
}
