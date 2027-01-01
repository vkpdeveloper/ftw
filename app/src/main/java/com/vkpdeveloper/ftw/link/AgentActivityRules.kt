package com.vkpdeveloper.ftw.link

/**
 * What the status bar chip says while an agent uses the phone ([AgentActivity]):
 * one word for what it does now, the lines of what it did lately, and which
 * agent's mark to show. Pure, so it is tested as it is.
 */
internal object AgentActivityRules {
    /** Words in the chip. Android 16 shows a chip's text whole up to 7 characters; "Scrolling" and "Needs you" may lose a letter there. */
    enum class Doing(val word: String) {
        READING("Reading"),
        LOOKING("Looking"),
        TAPPING("Tapping"),
        TYPING("Typing"),
        SCROLLING("Scrolling"),
        SWIPING("Swiping"),
        OPENING("Opening"),
        SETTING("Setting"),
        BACK("Back"),
        HOME("Home"),
        WAITING("Waiting"),
        DRAWING("Drawing"),
        ;

        /** Its line under the notification: "Tapping in WhatsApp", "Opening Chrome", "Going back". */
        fun line(app: String?): String = when (this) {
            READING -> if (app == null) "Reading the screen" else "Reading $app"
            LOOKING -> if (app == null) "Looking at the screen" else "Looking at $app"
            OPENING -> "Opening ${app ?: "an app"}"
            BACK -> "Going back"
            HOME -> "Going home"
            WAITING -> if (app == null) "Waiting on the screen" else "Waiting in $app"
            SETTING -> if (app == null) "Setting a value" else "Setting a value in $app"
            DRAWING -> "Drawing on the screen"
            else -> if (app == null) word else "$word in $app"
        }
    }

    /** The chip once the agent waits on the person: a question to answer, or a step that is theirs. */
    const val NEEDS_YOU = "Needs you"

    /** The chip between requests, while the agent thinks. */
    const val WORKING = "Working"

    /** With no request for this long, the chip says [WORKING] instead of the last action. */
    const val IDLE_MS = 4_000L

    /**
     * Whether the look at a computer due at [checkAt] comes late enough to find
     * it quiet since its last action at [lastAt] (all by uptime), so a request
     * that ends before then needs no look of its own.
     */
    fun checkStands(checkAt: Long, lastAt: Long, now: Long): Boolean = checkAt > now && checkAt - lastAt >= IDLE_MS

    /** The chip changes at most this often, however fast the agent's requests come. */
    const val UPDATE_MS = 1_000L

    /** Lines of recent actions under the notification. */
    const val RECENT = 4

    /** An `agent.act` action as a word, or null for none of ours. */
    fun act(action: String, nav: String? = null): Doing? = when (action) {
        "tap", "long_press", "focus" -> Doing.TAPPING
        "type", "clear", "key" -> Doing.TYPING
        "scroll" -> Doing.SCROLLING
        "swipe", "pinch" -> Doing.SWIPING
        "set" -> Doing.SETTING
        "intent", "open", "app_action" -> Doing.OPENING
        "wait" -> Doing.WAITING
        "nav" -> when (nav) {
            "back" -> Doing.BACK
            "home" -> Doing.HOME
            else -> Doing.OPENING
        }
        else -> null
    }

    /** What an `open` style nav brings up, for its line. */
    fun navTarget(nav: String?): String? = when (nav) {
        "recents" -> "recent apps"
        "notifications" -> "notifications"
        "quick_settings" -> "quick settings"
        else -> null
    }

    /** Agents whose mark CalmOS has, by the ids the computer sends (Settings > AI agents there). */
    val MARKED = setOf("claude", "codex", "opencode", "antigravity", "cursor", "copilot", "windsurf", "zed", "cline", "goose", "amp", "kiro", "pi")

    private val WORD = Regex("[^a-z0-9]+")

    /**
     * The agent's mark: the id the computer sent when it has one, else a guess
     * from the name (older CalmOS on the computer sends none). Null shows
     * the name's first letters instead.
     */
    fun mark(app: String?, name: String): String? {
        app?.trim()?.lowercase()?.let { if (it in MARKED) return it }
        val lower = name.lowercase()
        val words = lower.split(WORD).filter { it.isNotEmpty() }.toSet()
        return when {
            "claude" in lower -> "claude"
            "codex" in lower || "chatgpt" in lower -> "codex"
            "opencode" in lower -> "opencode"
            "antigravity" in lower || "gemini" in words || "agy" in words -> "antigravity"
            "grok" in words || "cursor" in words -> "cursor"
            "copilot" in lower -> "copilot"
            "devin" in words || "windsurf" in lower -> "windsurf"
            "zed" in words -> "zed"
            "cline" in words -> "cline"
            "goose" in words -> "goose"
            "amp" in words -> "amp"
            "kiro" in words -> "kiro"
            "pi" in words -> "pi"
            else -> null
        }
    }

    /**
     * Letters for an agent with no mark: "T3" for "T3 Code", "D" for
     * "Droid". Null for the stand-in name of an agent that gave none.
     */
    fun letters(name: String): String? {
        if (name == AgentRules.name(null)) return null
        val first = name.trim().split(' ').firstOrNull { it.isNotEmpty() } ?: return null
        val word = first.filter { it.isLetterOrDigit() }
        if (word.isEmpty()) return null
        return if (word.length <= 2) word.uppercase() else word.substring(0, 1).uppercase()
    }

    /** Recent lines, newest first: a line said again moves to the top instead of showing twice. */
    fun remember(recent: ArrayDeque<String>, line: String) {
        recent.remove(line)
        recent.addFirst(line)
        while (recent.size > RECENT) recent.removeLast()
    }

    /** The chip's word now. */
    fun chip(needsYou: Boolean, doing: Doing?, busy: Boolean, sinceLastMs: Long): String = when {
        needsYou -> NEEDS_YOU
        doing == null -> WORKING
        !busy && sinceLastMs >= IDLE_MS -> WORKING
        else -> doing.word
    }
}
