package com.vkpdeveloper.ftw.link

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Dev Mode's accessibility check (`dev.inspect`, and the phone's Inspect
 * overlay, [DevInspector]): problems a screen reader or a thumb runs into on a
 * test app's screen, read from the same [AgentNode] list agents get. Free of
 * Android, so every rule is tested on saved screens.
 *
 * The rules:
 * - [Rule.NO_LABEL]: something that can be pressed with no text, no
 *   description, nothing labelling it and no words inside it.
 * - [Rule.SMALL_TARGET]: something that can be pressed smaller than 48 × 48 dp,
 *   unless a bigger pressable view around it takes the tap.
 * - [Rule.IMAGE_NO_DESC]: an image a screen reader stops on with nothing to say.
 *   Decorative images never reach the list, since Android leaves out views
 *   that aren't important for accessibility.
 * - [Rule.FIELD_NO_LABEL]: a text field with no hint, description or label.
 * - [Rule.DUPLICATE_LABEL]: views side by side (one parent) that can each be
 *   pressed and say the same words.
 * - [Rule.OFFSCREEN_FOCUS]: a view that takes focus placed wholly outside
 *   the screen, not in something that scrolls to it (a drawer moved aside
 *   instead of hidden).
 */
object DevA11yChecks {
    /** The smallest tap target, each way, in dp. */
    const val MIN_TARGET_DP = 48

    enum class Rule(val wire: String, val title: String) {
        NO_LABEL("no_label", "No label"),
        SMALL_TARGET("small_target", "Small tap target"),
        IMAGE_NO_DESC("image_no_description", "Image without description"),
        FIELD_NO_LABEL("field_no_label", "Field without label"),
        DUPLICATE_LABEL("duplicate_label", "Duplicate labels"),
        OFFSCREEN_FOCUS("offscreen_focus", "Off-screen focus"),
    }

    /** One problem on the view [raw] (its place in the full node list). */
    data class Issue(val raw: Int, val rule: Rule, val text: String)

    /**
     * Every problem on a screen of [nodes] [w]×[h] px, with [density] px per dp.
     * [hintsKnown]: the phone reports hints (Android 8+); without, a field's
     * hint shows as its text and the field rule is left out. [labelled]: the
     * views (by their place in [nodes]) another view says it labels.
     */
    fun check(
        nodes: List<AgentNode>,
        w: Int,
        h: Int,
        density: Float,
        hintsKnown: Boolean = true,
        labelled: Set<Int> = emptySet(),
    ): List<Issue> {
        val out = ArrayList<Issue>()
        val dp = if (density > 0f) density else 1f
        for (index in nodes.indices) {
            val node = nodes[index]
            if (!node.visible) {
                offscreen(nodes, index, w, h)?.let { out += it }
                continue
            }
            val pressable = node.click || node.long
            if (pressable && !node.edit && !hasOwnWords(node) && node.hint == null && index !in labelled && !wordsInside(nodes, index)) {
                out += Issue(index, Rule.NO_LABEL, "${name(node)} can be pressed but has nothing for a screen reader to say. Give it a content description or text.")
            }
            if (pressable) small(nodes, index, dp)?.let { out += it }
            if (isImage(node) && !pressable && !hasOwnWords(node) && !insideLabelledPress(nodes, index)) {
                out += Issue(index, Rule.IMAGE_NO_DESC, "${name(node)} has no description. Give it one, or mark it as decorative so screen readers skip it.")
            }
            if (hintsKnown && node.edit && node.hint == null && node.desc == null && index !in labelled && !wordsInside(nodes, index)) {
                out += Issue(index, Rule.FIELD_NO_LABEL, "${name(node)} has no hint or label, so nobody using a screen reader knows what to type. Give it a hint or a label.")
            }
        }
        out += duplicates(nodes)
        return out.sortedWith(compareBy<Issue> { it.raw }.thenBy { it.rule.ordinal })
    }

    /** How [node] is named in an issue: its kind and id, else its words. */
    fun name(node: AgentNode): String {
        val words = node.shownText ?: node.shownDesc ?: node.hint
        return when {
            node.id != null -> "${node.cls} \"${node.id}\""
            words != null -> "${node.cls} \"${clip(words)}\""
            else -> node.cls
        }
    }

    private fun clip(text: String): String = text.replace('\n', ' ').trim().let { if (it.length > 40) it.take(39) + "…" else it }

    private fun hasOwnWords(node: AgentNode): Boolean = !node.text.isNullOrBlank() || !node.desc.isNullOrBlank()

    /**
     * A view under [index] that gives it words: text or a description on a view that isn't pressable itself. A
     * pressable view inside is an action of its own, so nothing under it counts either.
     */
    private fun wordsInside(nodes: List<AgentNode>, index: Int): Boolean {
        var skipBelow = -1
        for (at in under(nodes, index)) {
            val n = nodes[at]
            if (skipBelow >= 0 && n.depth > skipBelow) continue
            skipBelow = -1
            if (n.click || n.long) {
                skipBelow = n.depth
                continue
            }
            if (n.visible && hasOwnWords(n)) return true
        }
        return false
    }

    /** The views under [index] in the full list, in reading order. */
    fun under(nodes: List<AgentNode>, index: Int): Sequence<Int> = sequence {
        val depth = nodes[index].depth
        var at = index + 1
        while (at < nodes.size && nodes[at].depth > depth) yield(at++)
    }

    /** [index]'s ancestors, nearest first. */
    fun ancestors(nodes: List<AgentNode>, index: Int): Sequence<Int> = sequence {
        var at = nodes[index].parent
        var steps = 0
        while (at >= 0 && steps++ < nodes.size) {
            yield(at)
            at = nodes[at].parent
        }
    }

    private fun isImage(node: AgentNode): Boolean = "Image" in node.cls && !node.edit

    /** An image inside a pressable view that has words of its own: part of a labelled button. */
    private fun insideLabelledPress(nodes: List<AgentNode>, index: Int): Boolean =
        ancestors(nodes, index).any { val n = nodes[it]; (n.click || n.long) && (hasOwnWords(n) || wordsInside(nodes, it)) }

    private fun small(nodes: List<AgentNode>, index: Int, dp: Float): Issue? {
        val node = nodes[index]
        val wDp = (node.r - node.l) / dp
        val hDp = (node.b - node.t) / dp
        if (wDp <= 0f || hDp <= 0f) return null
        // Half a dp of rounding: 48 dp at 2.625 px per dp is 126 px, not always exact.
        val limit = MIN_TARGET_DP - 0.5f
        if (wDp >= limit && hDp >= limit) return null
        // A list row cut by its list's edge while it scrolls in isn't small, only half shown.
        if (cutByScroll(nodes, index)) return null
        // A small switch or box inside a big row the person can press: the row takes the tap.
        if (ancestors(nodes, index).any { a -> val n = nodes[a]; (n.click || n.long) && (n.r - n.l) / dp >= limit && (n.b - n.t) / dp >= limit && contains(n, node) }) return null
        return Issue(index, Rule.SMALL_TARGET, "${name(node)} is ${wDp.roundToInt()} × ${hDp.roundToInt()} dp; a tap target needs at least $MIN_TARGET_DP × $MIN_TARGET_DP dp.")
    }

    private fun contains(outer: AgentNode, inner: AgentNode): Boolean =
        outer.l <= inner.l && outer.t <= inner.t && outer.r >= inner.r && outer.b >= inner.b

    /** Whether [index] touches an edge of a scrolling view around it, where Android cuts what is half scrolled in. */
    private fun cutByScroll(nodes: List<AgentNode>, index: Int): Boolean {
        val node = nodes[index]
        return ancestors(nodes, index).any { a ->
            val s = nodes[a]
            s.scroll && (node.t <= s.t || node.b >= s.b || node.l <= s.l || node.r >= s.r)
        }
    }

    private fun offscreen(nodes: List<AgentNode>, index: Int, w: Int, h: Int): Issue? {
        val node = nodes[index]
        if (!(node.focusable || node.click || node.long || node.edit)) return null
        if (w <= 0 || h <= 0 || !outside(node, w, h)) return null
        // Content below the fold of a scrolling view is reached by scrolling, as it should be.
        if (ancestors(nodes, index).any { nodes[it].scroll }) return null
        // Only the outermost such view: its children are the same problem. A parent still on screen isn't reported.
        if (ancestors(nodes, index).any { a -> val n = nodes[a]; !n.visible && (n.focusable || n.click || n.long || n.edit) && outside(n, w, h) }) return null
        return Issue(index, Rule.OFFSCREEN_FOCUS, "${name(node)} can take focus but sits outside the screen, so a screen reader may stop on it. Hide it while it's off screen.")
    }

    /** Whether [node] has a size and lies wholly outside a [w]×[h] screen. */
    private fun outside(node: AgentNode, w: Int, h: Int): Boolean =
        node.r > node.l && node.b > node.t && (node.r <= 0 || node.b <= 0 || node.l >= w || node.t >= h)

    /** Pressable views side by side (one parent) with the same words; one issue per set, on its first. */
    private fun duplicates(nodes: List<AgentNode>): List<Issue> {
        val groups = LinkedHashMap<Pair<Int, String>, MutableList<Int>>()
        for (index in nodes.indices) {
            val node = nodes[index]
            if (!node.visible || !(node.click || node.long) || node.parent < 0) continue
            val words = (node.shownText ?: node.shownDesc)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: continue
            groups.getOrPut(node.parent to words) { ArrayList() } += index
        }
        return groups.values.filter { it.size > 1 }.map { members ->
            val first = nodes[members.first()]
            val words = clip(first.shownText ?: first.shownDesc.orEmpty())
            Issue(members.first(), Rule.DUPLICATE_LABEL, "${members.size} views side by side are all called \"$words\", so a screen reader can't tell them apart. Say what each one does.")
        }
    }

    /**
     * The element number of [issue] as read_screen shows it ([kept]): its
     * own, else its nearest kept ancestor's; null when neither is listed.
     */
    fun numberOf(nodes: List<AgentNode>, kept: List<AgentTree.Kept>, issue: Issue): Int? {
        val byRaw = HashMap<Int, Int>(kept.size * 2)
        kept.forEach { byRaw[it.raw] = it.i }
        byRaw[issue.raw]?.let { return it }
        return ancestors(nodes, issue.raw).firstNotNullOfOrNull { byRaw[it] }
    }

    /** The issues as `dev.inspect` sends them: `{i, rule, text}`, with no `i` for a view read_screen doesn't list. */
    fun issuesJson(nodes: List<AgentNode>, kept: List<AgentTree.Kept>, issues: List<Issue>): JSONArray {
        val byRaw = HashMap<Int, Int>(kept.size * 2)
        kept.forEach { byRaw[it.raw] = it.i }
        val out = JSONArray()
        for (issue in issues) {
            val i = byRaw[issue.raw] ?: ancestors(nodes, issue.raw).firstNotNullOfOrNull { byRaw[it] }
            out.put(JSONObject().apply { if (i != null) put("i", i) }.put("rule", issue.rule.wire).put("text", issue.text))
        }
        return out
    }

    /** "4 issues on this screen", or that there are none. */
    fun summary(count: Int): String = when (count) {
        0 -> "No issues found on this screen."
        1 -> "1 issue on this screen"
        else -> "$count issues on this screen"
    }
}
