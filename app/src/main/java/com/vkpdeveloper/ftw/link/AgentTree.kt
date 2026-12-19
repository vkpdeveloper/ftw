package com.vkpdeveloper.ftw.link

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * One view on the phone's screen as agent control reads it, free of Android so
 * the rules over a screen can be tested. A screen is a list of these in
 * reading order (depth first, a parent before its children), window after
 * window; [parent] is an index in that list, -1 for a window's root.
 */
data class AgentNode(
    val parent: Int,
    val depth: Int,
    val cls: String,
    val text: String? = null,
    val desc: String? = null,
    val hint: String? = null,
    val id: String? = null,
    val l: Int = 0,
    val t: Int = 0,
    val r: Int = 0,
    val b: Int = 0,
    val visible: Boolean = true,
    val click: Boolean = false,
    val long: Boolean = false,
    val edit: Boolean = false,
    val scroll: Boolean = false,
    val check: Boolean = false,
    val checked: Boolean = false,
    val sel: Boolean = false,
    val focus: Boolean = false,
    val enabled: Boolean = true,
    val pw: Boolean = false,
    /** Its window's place from the top: 0 is the window drawn over all the others. */
    val z: Int = 0,
    /** Its range, for a slider, progress bar or number view that says one. */
    val rng: AgentRange? = null,
    /** A number wheel or picker ([AgentTree.isPicker]), set with `set`. */
    val pick: Boolean = false,
    /** It can take focus (Dev Mode's accessibility check, [DevA11yChecks]); not sent to agents. */
    val focusable: Boolean = false,
) {
    /** Text an agent may read: never a password field's. */
    val shownText: String? get() = if (pw) null else text
    val shownDesc: String? get() = if (pw) null else desc
}

/** The range a view says it has: from [min] to [max], at [current]. */
data class AgentRange(val min: Float, val max: Float, val current: Float)

/** A window as Android lists it, for choosing which ones a screen read walks. */
data class AgentWindow(
    val kind: Kind,
    val active: Boolean,
    val layer: Int,
    val l: Int,
    val t: Int,
    val r: Int,
    val b: Int,
) {
    enum class Kind { APP, SYSTEM, KEYBOARD, OVERLAY, DIVIDER, OTHER }
}

/**
 * The rules of a screen read: which windows, which views, their numbers, how
 * an element is found by its words, and what a press would press.
 */
object AgentTree {
    const val MAX_NODES = 600

    /** A view kept for the agent: its number [i], its place in the full list, and its box on the screen. */
    class Kept(val raw: Int, val i: Int, val depth: Int, val parent: Int?, val l: Int, val t: Int, val r: Int, val b: Int) {
        val cx: Int get() = (l + r) / 2
        val cy: Int get() = (t + b) / 2
        val area: Long get() = (r - l).toLong() * (b - t).toLong()
        fun contains(x: Int, y: Int): Boolean = x in l until r && y in t until b
    }

    /** A window picked for a read, and its place from the top (0 is on top). */
    data class Picked(val index: Int, val z: Int)

    // ---- windows ---------------------------------------------------------

    /**
     * The windows a read walks, the active one (the app in front) first, then
     * what is drawn over it: dialogs, the notification shade, system pop-ups.
     * The keyboard, accessibility overlays (the phone's own keep-awake window
     * among them) and the split-screen divider are left out, and so are the
     * status and navigation bars, which only repeat what the nav actions do.
     * An app window under the active one counts only beside it (split screen).
     */
    fun pickWindows(windows: List<AgentWindow>, screenW: Int, screenH: Int): List<Picked> {
        val usable = windows.indices.filter {
            val w = windows[it]
            w.kind != AgentWindow.Kind.KEYBOARD && w.kind != AgentWindow.Kind.OVERLAY && w.kind != AgentWindow.Kind.DIVIDER &&
                !(w.kind == AgentWindow.Kind.SYSTEM && !w.active && isBar(w, screenW, screenH))
        }
        val active = usable.firstOrNull { windows[it].active }
        val chosen = if (active == null) {
            usable
        } else {
            val a = windows[active]
            usable.filter { index ->
                val w = windows[index]
                index == active || w.layer > a.layer ||
                    (w.kind == AgentWindow.Kind.APP && !overlaps(w, a))
            }
        }
        val byLayer = chosen.sortedByDescending { windows[it].layer }
        val ordered = if (active != null && active in chosen) listOf(active) + byLayer.filter { it != active } else byLayer
        return ordered.map { Picked(it, byLayer.indexOf(it)) }
    }

    /** A thin strip across the whole top, bottom or side of the screen: the status bar or the navigation bar. */
    fun isBar(w: AgentWindow, screenW: Int, screenH: Int): Boolean {
        if (screenW <= 0 || screenH <= 0) return false
        val width = w.r - w.l
        val height = w.b - w.t
        val across = width >= screenW * 9 / 10 && height <= screenH * 12 / 100 && (w.t <= 0 || w.b >= screenH)
        val down = height >= screenH * 9 / 10 && width <= screenW * 12 / 100 && (w.l <= 0 || w.r >= screenW)
        return across || down
    }

    private fun overlaps(a: AgentWindow, b: AgentWindow): Boolean =
        a.l < b.r && b.l < a.r && a.t < b.b && b.t < a.b

    // ---- the views kept ----------------------------------------------------

    /** [node]'s box cut to the screen, or null when it isn't on it or the person can't see it. */
    fun box(node: AgentNode, screenW: Int, screenH: Int): IntArray? {
        if (!node.visible) return null
        val l = max(node.l, 0)
        val t = max(node.t, 0)
        val r = if (screenW > 0) min(node.r, screenW) else node.r
        val b = if (screenH > 0) min(node.b, screenH) else node.b
        if (r <= l || b <= t) return null
        return intArrayOf(l, t, r, b)
    }

    /** Whether a view says or does something: text, a description, a hint, or something to press, type in or scroll. */
    fun meaningful(node: AgentNode): Boolean =
        node.text != null || node.desc != null || node.hint != null ||
            node.click || node.long || node.edit || node.scroll || node.check || node.rng != null || node.pick

    /** A number wheel or picker: its class says so, or it scrolls and has a range. */
    fun isPicker(cls: String, scroll: Boolean, hasRange: Boolean): Boolean =
        "Picker" in cls || "Wheel" in cls || (scroll && hasRange)

    /**
     * The views an agent sees, numbered from 0 in reading order: those on the
     * screen that say or do something, or with [all] every one on the screen.
     * Each points to its nearest kept ancestor; at most [cap].
     */
    fun flatten(nodes: List<AgentNode>, screenW: Int, screenH: Int, all: Boolean = false, cap: Int = MAX_NODES): List<Kept> {
        val keptOf = IntArray(nodes.size) { -1 }
        val out = ArrayList<Kept>()
        for (index in nodes.indices) {
            if (out.size >= cap) break
            val node = nodes[index]
            val box = box(node, screenW, screenH) ?: continue
            if (!all && !meaningful(node)) continue
            var p = node.parent
            while (p >= 0 && keptOf[p] < 0) p = nodes[p].parent
            val parent = if (p >= 0) keptOf[p] else null
            val depth = if (parent == null) 0 else out[parent].depth + 1
            keptOf[index] = out.size
            out += Kept(index, out.size, depth, parent, box[0], box[1], box[2], box[3])
        }
        return out
    }

    /** "android.widget.Button" -> "Button"; nothing -> "View". */
    fun shortClass(name: CharSequence?): String {
        val full = name?.toString().orEmpty()
        return full.substringAfterLast('.').substringAfterLast('$').ifEmpty { "View" }
    }

    /** "com.whatsapp:id/send" -> "send". */
    fun shortId(name: String?): String? {
        if (name.isNullOrBlank()) return null
        return if (":id/" in name) name.substringAfter(":id/").ifEmpty { null } else name
    }

    /** One kept view as the wire sends it. */
    fun nodeJson(node: AgentNode, kept: Kept): JSONObject {
        val json = JSONObject().put("i", kept.i).put("cls", node.cls)
        node.shownText?.let { json.put("text", it) }
        node.shownDesc?.let { json.put("desc", it) }
        node.hint?.let { json.put("hint", it) }
        node.id?.let { json.put("id", it) }
        json.put("b", JSONArray().put(kept.l).put(kept.t).put(kept.r).put(kept.b))
        if (node.click) json.put("click", true)
        if (node.long) json.put("long", true)
        if (node.edit) json.put("edit", true)
        if (node.scroll) json.put("scroll", true)
        if (node.check) json.put("check", true).put("checked", node.checked)
        if (node.sel) json.put("sel", true)
        if (node.focus) json.put("focus", true)
        if (!node.enabled) json.put("dis", true)
        if (node.pw) json.put("pw", true)
        node.rng?.let { rng ->
            if (rng.min.isFinite() && rng.max.isFinite() && rng.current.isFinite()) {
                json.put("rng", JSONArray().put(wire(rng.min)).put(wire(rng.max)).put(wire(rng.current)))
            }
        }
        if (node.pick) json.put("pick", true)
        json.put("depth", kept.depth)
        kept.parent?.let { json.put("parent", it) }
        return json
    }

    /** A range's number on the wire: whole numbers without ".0". */
    private fun wire(value: Float): Any = if (value == floor(value) && abs(value) < 1e9f) value.toLong() else value.toDouble()

    fun nodesJson(nodes: List<AgentNode>, kept: List<Kept>): JSONArray =
        JSONArray().apply { kept.forEach { put(nodeJson(nodes[it.raw], it)) } }

    // ---- finding ---------------------------------------------------------

    enum class Field { TEXT, DESC, ID }

    /**
     * The kept view an agent means by [query]: its words contain it, any case
     * ([Field.TEXT] also looks at descriptions and hints, since an icon's
     * label is its description). An exact match wins, then (for typing,
     * [preferEdit]) a text field, then one that can be pressed (itself or a
     * kept ancestor), then one that is enabled, then the first in reading
     * order. Null when none matches.
     */
    fun find(nodes: List<AgentNode>, kept: List<Kept>, query: String, field: Field, preferEdit: Boolean = false): Kept? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        // A view's id given as its words ("login_field") finds it when no view shows those words.
        return matches(nodes, kept, q, field).ifEmpty { if (field == Field.TEXT) matches(nodes, kept, q, Field.ID) else emptyList() }
            .sortedWith(
                compareByDescending<Pair<Kept, Boolean>> { it.second }
                    .thenByDescending { preferEdit && nodes[it.first.raw].edit }
                    .thenByDescending { pressable(nodes, kept, it.first.i) != null }
                    .thenByDescending { nodes[it.first.raw].enabled }
                    .thenBy { it.first.i },
            )
            .firstOrNull()?.first
    }

    /**
     * The one kept view whose text, description or hint is [words] (case ignored),
     * to find an element again once the screen moved; null when none is, or
     * several are, since a guess could press the wrong one.
     */
    fun sameWords(nodes: List<AgentNode>, kept: List<Kept>, words: String): Int? {
        val q = words.trim().lowercase()
        if (q.isEmpty()) return null
        return kept.filter { k -> listOfNotNull(nodes[k.raw].shownText, nodes[k.raw].shownDesc, nodes[k.raw].hint).any { it.trim().lowercase() == q } }
            .singleOrNull()?.i
    }

    /** The only enabled text field on screen; null when there is none or more than one. */
    fun onlyEditable(nodes: List<AgentNode>, kept: List<Kept>): Int? =
        kept.filter { nodes[it.raw].edit && nodes[it.raw].enabled }.singleOrNull()?.i

    /** Every kept view whose words contain [q] (lower case), with whether one of them is exactly [q]. */
    private fun matches(nodes: List<AgentNode>, kept: List<Kept>, q: String, field: Field): List<Pair<Kept, Boolean>> =
        kept.mapNotNull { k ->
            val node = nodes[k.raw]
            val words = when (field) {
                Field.TEXT -> listOfNotNull(node.shownText, node.shownDesc, node.hint)
                Field.DESC -> listOfNotNull(node.shownDesc)
                Field.ID -> listOfNotNull(node.id)
            }.map { it.lowercase() }
            if (words.none { q in it }) null else k to words.any { it.trim() == q }
        }

    /** The kept view a press on [i] lands on: [i] itself when it can be pressed, else its nearest kept ancestor that can. */
    fun pressable(nodes: List<AgentNode>, kept: List<Kept>, i: Int, long: Boolean = false): Int? {
        var at: Int? = i
        while (at != null) {
            val node = nodes[kept[at].raw]
            if (if (long) node.long else node.click) return at
            at = kept[at].parent
        }
        return null
    }

    /** The scrollable view for [i]: itself or its nearest kept scrollable ancestor; with no [i], the biggest one on screen. */
    fun scrollable(nodes: List<AgentNode>, kept: List<Kept>, i: Int?): Int? {
        if (i != null) {
            var at: Int? = i
            while (at != null) {
                if (nodes[kept[at].raw].scroll) return at
                at = kept[at].parent
            }
        }
        return kept.filter { nodes[it.raw].scroll }.maxByOrNull { it.area }?.i
    }

    /** The first text field inside kept view [i] (or [i] itself). */
    fun editableIn(nodes: List<AgentNode>, kept: List<Kept>, i: Int): Int? {
        if (nodes[kept[i].raw].edit) return i
        return descendants(kept, i).firstOrNull { nodes[kept[it].raw].edit }
    }

    /**
     * The field to type in after [requested] was clicked for focus: the view
     * with input focus [now] when focus moved to it from [before] and it
     * takes text (a browser's address bar opens a new editor), else
     * [requested]. Never a field that kept the focus it had before.
     */
    fun <T : Any> typingField(requested: T, before: T?, now: T?, nowEditable: Boolean): T =
        if (now != null && now != before && nowEditable) now else requested

    /** Kept views under [i], in reading order. */
    fun descendants(kept: List<Kept>, i: Int): List<Int> {
        val out = ArrayList<Int>()
        val depth = kept[i].depth
        var at = i + 1
        while (at < kept.size && kept[at].depth > depth) out += at++
        return out
    }

    /**
     * What a press at ([x], [y]) lands on: the deepest view there that can be
     * pressed, in the window on top; else the deepest view there with words.
     */
    fun hit(nodes: List<AgentNode>, kept: List<Kept>, x: Int, y: Int, long: Boolean = false): Int? {
        fun best(filter: (AgentNode) -> Boolean): Int? = kept
            .filter { it.contains(x, y) && filter(nodes[it.raw]) }
            .sortedWith(compareBy<Kept> { nodes[it.raw].z }.thenByDescending { it.depth }.thenByDescending { it.i })
            .firstOrNull()?.i
        return best { if (long) it.long || it.click else it.click } ?: best { it.shownText != null || it.shownDesc != null }
    }

    /** The scrollable view under ([x], [y]), the deepest in the window on top. */
    fun scrollableAt(nodes: List<AgentNode>, kept: List<Kept>, x: Int, y: Int): Int? = kept
        .filter { it.contains(x, y) && nodes[it.raw].scroll }
        .sortedWith(compareBy<Kept> { nodes[it.raw].z }.thenByDescending { it.depth })
        .firstOrNull()?.i

    /**
     * The words of what a press on kept view [i] would press: its own text
     * and description, and its views' text when it holds only one or two
     * labels (a button with an icon and a price, not a chat row with a name,
     * a preview and a time, whose preview may say anything). Ids apart.
     */
    fun labels(nodes: List<AgentNode>, kept: List<Kept>, i: Int): Pair<List<String>, List<String>> {
        val node = nodes[kept[i].raw]
        val texts = listOfNotNull(node.shownText, node.shownDesc).toMutableList()
        val inner = descendants(kept, i).map { nodes[kept[it].raw] }.mapNotNull { it.shownText ?: it.shownDesc }
        if (inner.size <= 2) texts += inner
        return texts to listOfNotNull(node.id)
    }

    /** A short name for kept view [i] in a question: its text, description, a label inside, or its id. */
    fun label(nodes: List<AgentNode>, kept: List<Kept>, i: Int): String? {
        val node = nodes[kept[i].raw]
        return node.shownText ?: node.shownDesc
            ?: descendants(kept, i).asSequence().map { nodes[kept[it].raw] }.mapNotNull { it.shownText ?: it.shownDesc }.firstOrNull()
            ?: node.id
    }

    /** What is about to go out: the text in the focused text field, else in the first one that has any. */
    fun draft(nodes: List<AgentNode>, kept: List<Kept>): String? {
        val fields = kept.map { nodes[it.raw] }.filter { it.edit && !it.pw && it.text != null }
        return (fields.firstOrNull { it.focus } ?: fields.firstOrNull())?.text
    }

    /** Whether kept view [i] sits in a SearchView. */
    fun inSearchView(nodes: List<AgentNode>, i: Int): Boolean {
        var at = nodes[i].parent
        var steps = 0
        while (at >= 0 && steps++ < 12) {
            if ("SearchView" in nodes[at].cls || "SearchBar" in nodes[at].cls) return true
            at = nodes[at].parent
        }
        return false
    }

    /**
     * The same view on a newer read of the screen, for an element number whose
     * view moved or was rebuilt: same class, id, text and description (text is
     * left out for a text field, which may have changed). Only when exactly
     * one view on the screen is that view: with two "Reply" buttons in a list
     * that scrolled, guessing could press the wrong one. Null otherwise, and
     * when the view had no words or id to know it by.
     */
    fun relocate(old: AgentNode, nodes: List<AgentNode>, kept: List<Kept>): Int? {
        if (!labeled(old)) return null
        return kept.filter { same(old, nodes[it.raw]) }.singleOrNull()?.i
    }

    /** Whether a view has words, a hint (an empty text field's only words) or an id to know it by again. */
    fun labeled(node: AgentNode): Boolean = node.text != null || node.desc != null || node.id != null || node.hint != null

    /**
     * Whether [now] is still the view [then] was: same class, id, description
     * and text (a text field's text may change). A view with nothing to know
     * it by must also be where it was, since a list reuses its rows.
     */
    fun same(then: AgentNode, now: AgentNode): Boolean {
        val words = then.cls == now.cls && then.id == now.id && then.desc == now.desc && (then.edit || then.text == now.text)
        // A field known only by its hint must still show that hint.
        val byHint = then.text != null || then.desc != null || then.id != null || then.hint == now.hint
        if (!words || !byHint) return false
        return labeled(then) || (then.l == now.l && then.t == now.t && then.r == now.r && then.b == now.b)
    }

    /**
     * Whether [now] is still the view [then] was though its words changed: a
     * picker, a view with a range, or a view inside a picker ([inPicker]).
     * Any other label may be a list row reused in the same place for another
     * item, so its words must not change. Same class, id and box.
     */
    fun sameValueView(then: AgentNode, now: AgentNode, inPicker: Boolean = false): Boolean =
        then.cls == now.cls && then.id == now.id &&
            then.l == now.l && then.t == now.t && then.r == now.r && then.b == now.b &&
            (then.pick || then.rng != null || inPicker)

    /**
     * Whether kept view [i] is a picker or a view with a range, or sits inside
     * one (a kept ancestor). Views it holds do not count: a list row with a
     * slider in it is still a row whose words must not change.
     */
    fun insidePicker(nodes: List<AgentNode>, kept: List<Kept>, i: Int): Boolean {
        var at: Int? = i
        while (at != null) {
            val node = nodes[kept[at].raw]
            if (node.pick || node.rng != null) return true
            at = kept[at].parent
        }
        return false
    }

    /** The view with a range for kept view [i]: itself, else the first inside it, else its nearest kept ancestor. */
    fun ranged(nodes: List<AgentNode>, kept: List<Kept>, i: Int): Int? =
        around(kept, i).firstOrNull { nodes[kept[it].raw].rng != null }

    /** The number wheel or picker for kept view [i]: itself, else the first inside it, else its nearest kept ancestor. */
    fun pickerFor(nodes: List<AgentNode>, kept: List<Kept>, i: Int): Int? =
        around(kept, i).firstOrNull { nodes[kept[it].raw].pick }

    /** A scrolling view for kept view [i] that may be a wheel: itself, else the first inside it, else its nearest kept ancestor. */
    fun scrollsAround(nodes: List<AgentNode>, kept: List<Kept>, i: Int): Int? =
        around(kept, i).firstOrNull { nodes[kept[it].raw].scroll }

    /** [i], the kept views under it, then its kept ancestors from the nearest. */
    private fun around(kept: List<Kept>, i: Int): Sequence<Int> = sequence {
        yield(i)
        yieldAll(descendants(kept, i))
        var at = kept[i].parent
        while (at != null) {
            yield(at)
            at = kept[at].parent
        }
    }

    /** Whether kept view [inner] is [outer] or under it. */
    fun within(kept: List<Kept>, inner: Int, outer: Int): Boolean = inner == outer || inner in descendants(kept, outer)

    /** The kept view at ([x], [y]) to set: the deepest there, in the window on top. */
    fun settableAt(nodes: List<AgentNode>, kept: List<Kept>, x: Int, y: Int): Int? = kept
        .filter { it.contains(x, y) }
        .sortedWith(compareBy<Kept> { nodes[it.raw].z }.thenByDescending { it.depth }.thenByDescending { it.i })
        .firstOrNull()?.i

    /** [w]×[h] scaled down to fit [maxSize] on its long side, never up. */
    fun fit(w: Int, h: Int, maxSize: Int): Pair<Int, Int> {
        val long = max(w, h)
        if (long <= maxSize || long <= 0) return w to h
        val scale = maxSize.toDouble() / long
        return max(1, Math.round(w * scale).toInt()) to max(1, Math.round(h * scale).toInt())
    }

    /**
     * A swipe that scrolls the box [l],[t],[r],[b] in [direction] ("down"
     * shows what is further down, so the finger moves up): x1, y1, x2, y2.
     * A page moves about 70% of the box, [half] about 35%. Kept off the
     * screen's edges, where Android takes swipes for back, home and the shade.
     */
    fun scrollSwipe(l: Int, t: Int, r: Int, b: Int, screenW: Int, screenH: Int, direction: String, half: Boolean): IntArray {
        var left = max(l, screenW * 8 / 100)
        var right = min(r, screenW * 92 / 100)
        var top = max(t, screenH * 10 / 100)
        var bottom = min(b, screenH * 90 / 100)
        if (right - left < 2) {
            left = screenW * 8 / 100
            right = screenW * 92 / 100
        }
        if (bottom - top < 2) {
            top = screenH * 10 / 100
            bottom = screenH * 90 / 100
        }
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        val share = if (half) 0.35 else 0.7
        val dy = ((bottom - top) * share / 2).toInt()
        val dx = ((right - left) * share / 2).toInt()
        return when (direction) {
            "up" -> intArrayOf(cx, cy - dy, cx, cy + dy)
            "left" -> intArrayOf(cx - dx, cy, cx + dx, cy)
            "right" -> intArrayOf(cx + dx, cy, cx - dx, cy)
            else -> intArrayOf(cx, cy + dy, cx, cy - dy)
        }
    }

    /** The reply of agent.screen. */
    fun screenJson(
        pkg: String,
        app: String,
        title: String?,
        w: Int,
        h: Int,
        rotation: Int,
        keyboard: Boolean,
        nodes: List<AgentNode>,
        kept: List<Kept>,
        snap: Int,
    ): JSONObject = JSONObject()
        .put("pkg", pkg)
        .put("app", app)
        .apply { if (!title.isNullOrBlank() && title != app) put("activity", title) }
        .put("w", w)
        .put("h", h)
        .put("rotation", rotation)
        .put("keyboard", keyboard)
        .put("nodes", nodesJson(nodes, kept))
        .put("snap", snap)
}
