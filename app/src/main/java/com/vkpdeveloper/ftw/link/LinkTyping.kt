package com.vkpdeveloper.ftw.link

import android.os.Build
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * `control.input` (phones that list `typing`): what the computer's keyboard
 * typed since its last message, in order, in one request. Text goes into the
 * focused field as committed text, the way the phone's own keyboard commits a
 * finished word, so any script, emoji or accent typed with the computer's
 * input method arrives as it was composed there. Keys go as key presses with
 * their modifiers (Shift to select, Ctrl for words, undo and redo), so the
 * app's own text handling moves, selects and deletes the way it does for a
 * hardware keyboard on the phone.
 *
 * Only what was typed on the computer is replayed, through the input
 * connection [PhoneControlService] already has as Android 13's accessibility
 * keyboard. Nothing on the screen is read.
 */
object LinkTyping {
    const val FEATURE = "typing"
    const val REQUEST = "control.input"

    /** At most this many parts in one message. */
    const val MAX_OPS = 200
    /** A held key's presses gathered into one part, at most. */
    const val MAX_COUNT = 100
    /** All text in one message, at most. */
    const val MAX_TOTAL_TEXT = 20_000
    /** Characters before the cursor one text part may take back, at most (a replaced accent, a reconverted word). */
    const val MAX_REPLACE = 64

    /** Typing from the computer needs Android 13's accessibility keyboard. */
    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** How far a key moves or deletes when it does more than one character. */
    enum class By { WORD, LINE, DOC }

    sealed class Op {
        /** [text] committed at the cursor, after taking back [replace] UTF-16 units before it. */
        data class Text(val text: String, val replace: Int = 0) : Op()

        /** [key] pressed [count] times, with Shift held when [shift]. */
        data class Key(val key: String, val shift: Boolean = false, val by: By? = null, val count: Int = 1) : Op()
    }

    /** `control.key` names, and the keys only `control.input` takes. */
    val KEYS = LinkControl.KEYS + setOf("undo", "redo", "page_up", "page_down")

    /** Keys done with the field's own menu action rather than a key press. */
    val MENU_KEYS = setOf("select_all", "copy", "cut")

    /** The `ops` of a `control.input`. */
    fun parse(array: JSONArray?): List<Op> {
        if (array == null || array.length() == 0) return emptyList()
        if (array.length() > MAX_OPS) throw LinkError.failed("That was too much at once")
        var total = 0
        return List(array.length()) { i ->
            val part = array.optJSONObject(i) ?: throw LinkError.failed("The phone did not understand that")
            if (part.has("text")) {
                val text = part.optString("text")
                total += text.length
                if (text.length > LinkControl.MAX_TEXT || total > MAX_TOTAL_TEXT) throw LinkError.failed("That was too much at once")
                Op.Text(text, part.optInt("replace", 0).coerceIn(0, MAX_REPLACE))
            } else {
                parseKey(part)
            }
        }
    }

    private fun parseKey(part: JSONObject): Op.Key {
        val key = part.optString("key")
        if (key !in KEYS) throw LinkError.unsupported("This phone does not know the key $key")
        val by = when (val name = part.optString("by", "")) {
            "" -> null
            "word" -> By.WORD
            "line" -> By.LINE
            "doc" -> By.DOC
            else -> throw LinkError.unsupported("This phone does not know $name")
        }
        return Op.Key(key, part.optBoolean("shift"), by, part.optInt("count", 1).coerceIn(1, MAX_COUNT))
    }

    /** One key event the service sends: down or up, its key code and the modifiers held. */
    data class Stroke(val down: Boolean, val code: Int, val meta: Int = 0)

    const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    const val CTRL = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

    /**
     * The key events for [op], in order, or null for a key done with a menu
     * action ([MENU_KEYS]). Shift is pressed and released around the keys it
     * holds, as a hardware keyboard does, since a text field selects while
     * Shift is down rather than reading it from each key.
     */
    fun strokes(op: Op.Key): List<Stroke>? {
        if (op.key in MENU_KEYS) return null
        val once: List<Stroke> = when {
            op.key == "undo" -> press(KeyEvent.KEYCODE_Z, CTRL)
            op.key == "redo" -> press(KeyEvent.KEYCODE_Z, CTRL or SHIFT)
            // Deleting to the start (or end) of the line: select to there, then delete the selection.
            op.by == By.LINE && (op.key == "backspace" || op.key == "delete") -> {
                val edge = if (op.key == "backspace") KeyEvent.KEYCODE_MOVE_HOME else KeyEvent.KEYCODE_MOVE_END
                shifted(press(edge, SHIFT)) + press(code(op.key)!!)
            }
            else -> {
                val keyCode = code(op.key) ?: return emptyList()
                val meta = when (op.by) {
                    By.WORD -> if (op.key in WORD_KEYS) CTRL else 0
                    By.DOC -> if (op.key == "home" || op.key == "end") CTRL else 0
                    else -> 0
                }
                val keys = List(op.count) { press(keyCode, meta or (if (op.shift) SHIFT else 0)) }.flatten()
                // One Shift held across all the presses, so a held Shift+arrow grows one selection.
                return if (op.shift) shifted(keys) else keys
            }
        }
        return List(op.count) { once }.flatten()
    }

    private val WORD_KEYS = setOf("left", "right", "backspace", "delete")

    private fun press(code: Int, meta: Int = 0) = listOf(Stroke(true, code, meta), Stroke(false, code, meta))

    private fun shifted(keys: List<Stroke>) =
        listOf(Stroke(true, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT)) + keys + Stroke(false, KeyEvent.KEYCODE_SHIFT_LEFT, 0)

    /** The key code for a `control.key` name, or null for a name with none. */
    fun code(key: String): Int? = when (key) {
        "backspace" -> KeyEvent.KEYCODE_DEL
        "delete" -> KeyEvent.KEYCODE_FORWARD_DEL
        "enter" -> KeyEvent.KEYCODE_ENTER
        "tab" -> KeyEvent.KEYCODE_TAB
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "home" -> KeyEvent.KEYCODE_MOVE_HOME
        "end" -> KeyEvent.KEYCODE_MOVE_END
        "page_up" -> KeyEvent.KEYCODE_PAGE_UP
        "page_down" -> KeyEvent.KEYCODE_PAGE_DOWN
        else -> null
    }

    /** The field's menu action for a [MENU_KEYS] name. */
    fun menuAction(key: String): Int? = when (key) {
        "select_all" -> android.R.id.selectAll
        "copy" -> android.R.id.copy
        "cut" -> android.R.id.cut
        else -> null
    }
}
