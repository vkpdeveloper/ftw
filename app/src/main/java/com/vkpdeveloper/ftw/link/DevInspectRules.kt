package com.vkpdeveloper.ftw.link

import kotlin.math.roundToInt

/**
 * What Dev Mode's Inspect overlay ([DevInspector]) shows, free of Android so
 * it can be tested: which views belong to the test app, which one a tap
 * picks, and the words of the details panel.
 */
object DevInspectRules {
    /** The most views the overlay outlines; a screen past it says so. */
    const val MAX_SHOWN = 6_000

    const val NO_ID = "No id. In Compose, set testTagsAsResourceId = true to see test tags here."
    const val CUT = "Only the first 6000 elements are shown."
    const val WEB = "Web content may be incomplete."
    const val NOT_TEST_APP = "Inspect works on test apps."

    /** The root (place in [nodes]) of the window [index] is in. */
    fun rootOf(nodes: List<AgentNode>, index: Int): Int {
        var at = index
        var steps = 0
        while (nodes[at].parent >= 0 && steps++ < nodes.size) at = nodes[at].parent
        return at
    }

    /** Whether view [index] is in a window of one of [apps], by each window's app ([windowPkgs], by root). */
    fun inApps(nodes: List<AgentNode>, windowPkgs: Map<Int, String>, index: Int, apps: Set<String>): Boolean =
        windowPkgs[rootOf(nodes, index)] in apps

    /**
     * The place in [shown] of the view a tap at ([x], [y]) picks: the smallest
     * there in the window on top, the deepest on a tie. Null when none is there.
     */
    fun pick(nodes: List<AgentNode>, shown: List<AgentTree.Kept>, x: Int, y: Int): Int? = shown.indices
        .filter { shown[it].contains(x, y) }
        .sortedWith(compareBy<Int> { nodes[shown[it].raw].z }.thenBy { shown[it].area }.thenByDescending { shown[it].depth }.thenByDescending { it })
        .firstOrNull()

    /** The place in [shown] of the view [raw]: itself, else its nearest shown ancestor. */
    fun shownFor(nodes: List<AgentNode>, shown: List<AgentTree.Kept>, raw: Int): Int? {
        val byRaw = HashMap<Int, Int>(shown.size * 2)
        shown.forEachIndexed { at, kept -> byRaw[kept.raw] = at }
        byRaw[raw]?.let { return it }
        return DevA11yChecks.ancestors(nodes, raw).firstNotNullOfOrNull { byRaw[it] }
    }

    /** "FrameLayout › LinearLayout › Button": the classes from the window's root down to [index], at most [most] (the nearest kept). */
    fun path(nodes: List<AgentNode>, index: Int, most: Int = 8): String {
        val chain = (listOf(index) + DevA11yChecks.ancestors(nodes, index).toList()).map { nodes[it].cls }.reversed()
        val kept = if (chain.size > most) listOf("…") + chain.takeLast(most) else chain
        return kept.joinToString(" › ")
    }

    /** px as dp, whole. */
    fun dp(px: Int, density: Float): Int = if (density > 0f) (px / density).roundToInt() else px

    /**
     * The details panel's lines for view [index]: class, id, words, hint,
     * box in px and dp, flags, path, then its issues. A password field says
     * only that it is one: its words are never shown.
     */
    fun details(nodes: List<AgentNode>, index: Int, density: Float, issues: List<DevA11yChecks.Issue>): List<String> {
        val node = nodes[index]
        val lines = ArrayList<String>()
        lines += node.cls
        lines += node.id?.let { "id: $it" } ?: NO_ID
        if (node.pw) {
            lines += "password field"
        } else {
            node.text?.let { lines += "text: \"${oneLine(it)}\"" }
            node.desc?.let { lines += "description: \"${oneLine(it)}\"" }
            node.hint?.let { lines += "hint: \"${oneLine(it)}\"" }
        }
        val w = node.r - node.l
        val h = node.b - node.t
        lines += "bounds: [${node.l},${node.t}][${node.r},${node.b}] px"
        lines += "size: $w × $h px, ${dp(w, density)} × ${dp(h, density)} dp"
        lines += "flags: ${flags(node)}"
        lines += "path: ${path(nodes, index)}"
        for (issue in issues.filter { it.raw == index }) lines += "${issue.rule.title}: ${issue.text}"
        return lines
    }

    fun flags(node: AgentNode): String = listOfNotNull(
        "clickable".takeIf { node.click },
        "long-clickable".takeIf { node.long },
        "focusable".takeIf { node.focusable },
        if (node.enabled) "enabled" else "disabled",
        (if (node.checked) "checked" else "not checked").takeIf { node.check },
        "scrollable".takeIf { node.scroll },
        "editable".takeIf { node.edit },
        "selected".takeIf { node.sel },
    ).joinToString(", ")

    /** The label on an outline: its id, else its words, else its class. */
    fun tag(node: AgentNode): String = node.id ?: (node.shownText ?: node.shownDesc)?.let { "\"${oneLine(it).take(30)}\"" } ?: node.cls

    /** Whether the screen shows web content, which accessibility exposes only in part. */
    fun hasWeb(nodes: List<AgentNode>): Boolean = nodes.any { it.cls == "WebView" }

    private fun oneLine(text: String): String = text.replace('\n', ' ').trim().let { if (it.length > 200) it.take(199) + "…" else it }
}
