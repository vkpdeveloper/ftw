package com.vkpdeveloper.ftw.link

/**
 * How [ScreenConsentTap] knows Android's screen-share dialog and its buttons,
 * kept apart from Android's accessibility classes so it can be tested on its own.
 *
 * Phones build this dialog differently. AOSP gives its buttons ids
 * (`button_start` on Android 14, `android:id/button1` on Android 16), but a
 * phone maker's System UI may draw the same dialog with other ids or none
 * (OxygenOS's "Share your screen with CalmOS?" with a "Share entire screen"
 * choice and Cancel / Share screen buttons). So the dialog is known by its ids
 * or, failing those, by its shape: it names CalmOS, talks about the screen, and
 * has a start button and a cancel button.
 */
internal object ScreenConsentMatch {
    const val SYSTEM_UI = "com.android.systemui"

    /** One node of a window, as much of it as the matching needs. */
    interface Node {
        val text: String?
        val description: String?
        val viewId: String?
        val className: String?
        val clickable: Boolean
        val enabled: Boolean
        val parent: Node?
        val children: List<Node>
    }

    /** Android 14+'s start button, then the AlertDialog-style positive button (older Android, and Android 16). */
    val START_IDS = listOf("$SYSTEM_UI:id/button_start", "android:id/button1")
    val CANCEL_IDS = listOf("$SYSTEM_UI:id/button_cancel", "android:id/button2")
    val MODE_IDS = listOf("$SYSTEM_UI:id/screen_share_mode_options", "$SYSTEM_UI:id/screen_share_mode_spinner")

    /** Start buttons' text, matched whole so "Share" never hits "Share entire screen". English; the ids come first. */
    val START_TEXT = setOf("share screen", "start now", "start", "share", "start recording", "start sharing", "allow")
    private val CANCEL_TEXT = setOf("cancel", "don't allow", "deny", "not now")

    /** Words that say the dialog is about the screen, for a dialog known by its shape. */
    private val SCREEN_WORDS = listOf("screen", "share", "record", "cast")

    /** Words for the entire-screen choice, and for the one-app choice that must not stay picked. */
    val ENTIRE_WORDS = listOf("entire screen", "whole screen", "full screen")
    private val ONE_APP_WORDS = listOf("one app", "single app", "an app")

    private const val MAX_DEPTH = 30
    private const val MAX_CLIMB = 6

    fun isStartText(text: String): Boolean = norm(text) in START_TEXT

    private fun isCancelText(text: String): Boolean = norm(text) in CANCEL_TEXT

    /** Lower case, trimmed, curly apostrophes made straight. */
    private fun norm(text: String): String = text.trim().lowercase().replace('\u2019', '\'')

    /**
     * Whether [root] (a System UI window) is the screen-share dialog for [appName]
     * ("CalmOS", or "CalmOS debug" in debug builds).
     */
    fun isConsentDialog(root: Node, appName: String): Boolean {
        if (!namesApp(root, appName)) return false
        val nodes = all(root)
        if (nodes.any { it.viewId in START_IDS || it.viewId in CANCEL_IDS }) return true
        // No known ids: know it by its shape.
        val words = nodes.joinToString(" ") { "${it.text.orEmpty()} ${it.description.orEmpty()}" }.lowercase()
        if (SCREEN_WORDS.none { words.contains(it) }) return false
        return findStart(nodes) != null && nodes.any { node -> labels(node).any(::isCancelText) }
    }

    /** Whether the dialog's text names the app (its full name, or its first word). */
    fun namesApp(root: Node, appName: String): Boolean {
        val names = listOfNotNull(appName.lowercase().takeIf { it.isNotBlank() }, appName.substringBefore(' ').lowercase().takeIf { it.isNotBlank() })
        if (names.isEmpty()) return false
        return all(root).any { node -> labels(node).any { label -> names.any { label.lowercase().contains(it) } } }
    }

    /** The node to press to start the share: the start button by id, else by its words. */
    fun startButton(root: Node): Node? {
        val nodes = all(root)
        nodes.firstOrNull { it.viewId in START_IDS && it.enabled }?.let { return it }
        return findStart(nodes)
    }

    private fun findStart(nodes: List<Node>): Node? {
        for (node in nodes) {
            if (!node.enabled) continue
            if (labels(node).none(::isStartText)) continue
            if (inChoice(node)) continue
            clickable(node)?.takeIf { it.enabled }?.let { return it }
        }
        return null
    }

    /**
     * On Android 14+, what to press so the share is the entire screen: the
     * entire-screen item of the open list of choices, or the choice itself when
     * it says one app (to open that list). Null when nothing needs pressing.
     * [roots] are the System UI windows (the open list is often its own window).
     */
    fun entireScreenPress(roots: List<Node>, dialog: Node): Node? {
        for (root in roots + dialog) {
            val item = all(root).firstOrNull { node -> labels(node).any { label -> ENTIRE_WORDS.any { label.lowercase().contains(it) } } && inList(node) }
            if (item != null) return clickable(item) ?: item
        }
        val mode = all(dialog).firstOrNull { it.viewId in MODE_IDS || it.className.orEmpty().endsWith("Spinner") } ?: return null
        val picked = textOf(mode)
        if (picked.isEmpty() || ENTIRE_WORDS.any { picked.contains(it) }) return null
        if (ONE_APP_WORDS.none { picked.contains(it) }) return null
        return clickable(mode) ?: mode
    }

    /** Whether [node] sits in a list of choices, not in the dialog's own choice box. */
    private fun inList(node: Node): Boolean {
        var current = node.parent
        var depth = 0
        while (current != null && depth < MAX_CLIMB) {
            if (current.viewId in MODE_IDS || current.className.orEmpty().endsWith("Spinner")) return false
            val kind = current.className.orEmpty()
            if (kind.endsWith("ListView") || kind.endsWith("RecyclerView")) return true
            current = current.parent
            depth++
        }
        return false
    }

    /** Whether [node] is inside the choice of what to share, which is never the start button. */
    private fun inChoice(node: Node): Boolean {
        var current: Node? = node
        var depth = 0
        while (current != null && depth < MAX_CLIMB) {
            if (current.viewId in MODE_IDS || current.className.orEmpty().endsWith("Spinner")) return true
            current = current.parent
            depth++
        }
        return false
    }

    private fun textOf(node: Node): String {
        val parts = mutableListOf<String>()
        fun walk(n: Node, depth: Int) {
            parts += labels(n)
            if (depth < 3) n.children.forEach { walk(it, depth + 1) }
        }
        walk(node, 0)
        return parts.joinToString(" ").lowercase()
    }

    private fun labels(node: Node): List<String> = listOfNotNull(node.text, node.description).filter { it.isNotBlank() }

    /** [node] or the nearest ancestor that takes a click. */
    fun clickable(node: Node): Node? {
        var current: Node? = node
        var depth = 0
        while (current != null && depth < MAX_CLIMB) {
            if (current.clickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    /** Every node under [root], [root] first, depth first. */
    fun all(root: Node): List<Node> {
        val out = mutableListOf<Node>()
        fun walk(n: Node, depth: Int) {
            out += n
            if (depth < MAX_DEPTH) n.children.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return out
    }

    /**
     * One share's wait for its dialog. Window events only make it look sooner;
     * the wait is measured in time, so a busy System UI (a heads-up, the status
     * bar) can't use it up before the dialog appears. Each share gets its own.
     * A press that left the dialog showing is tried again, then as a tap.
     */
    class Attempt(private val startedAt: Long) {
        var presses = 0
            private set
        private var lastPressAt = 0L
        private var lastChoiceAt = Long.MIN_VALUE / 2

        fun expired(now: Long): Boolean = now - startedAt > WAIT_MS

        /** Whether the dialog, still showing, may be pressed now. */
        fun mayPress(now: Long): Boolean = !expired(now) && presses < MAX_PRESSES && (presses == 0 || now - lastPressAt >= AGAIN_MS)

        fun pressed(now: Long) {
            presses++
            lastPressAt = now
        }

        /** Whether the choice of what to share may be pressed now: once per [CHOICE_MS], so it isn't opened and shut. */
        fun mayChoose(now: Long): Boolean = !expired(now) && now - lastChoiceAt >= CHOICE_MS

        fun chose(now: Long) {
            lastChoiceAt = now
        }

        /** The first press is an accessibility click; one that didn't take is tried as a tap on the button. */
        val tapInstead: Boolean get() = presses > 0

        companion object {
            const val WAIT_MS = 30_000L
            const val AGAIN_MS = 800L
            const val MAX_PRESSES = 3
            const val CHOICE_MS = 600L
        }
    }
}
