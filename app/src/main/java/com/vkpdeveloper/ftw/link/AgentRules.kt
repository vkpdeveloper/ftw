package com.vkpdeveloper.ftw.link

/**
 * The words and names of agent control ([LinkAgent]), kept free of Android so
 * they can be tested on their own: an agent's name as the phone shows it,
 * what needs the person's OK, and the lines that ask for it.
 */
object AgentRules {
    const val MAX_NAME = 40
    const val MAX_TEXT = 300
    const val MAX_ACTION = 120
    const val MAX_NEARBY = 200
    private const val FALLBACK_NAME = "An AI agent"

    /**
     * An agent's name as the computer sent it, made safe to show: no control
     * or direction marks, spaces collapsed, at most [MAX_NAME] characters.
     */
    fun name(raw: String?): String {
        val clean = raw.orEmpty()
            .filterNot { Character.getType(it).toByte() in HIDDEN_TYPES }
            .replace(SPACES, " ")
            .trim()
        return cap(clean, MAX_NAME).ifEmpty { FALLBACK_NAME }
    }

    /** Control characters, direction marks and zero-width joiners, private use and unassigned code points. */
    private val HIDDEN_TYPES: Set<Byte> = setOf(Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.UNASSIGNED)
    private val SPACES = Regex("[\\p{Z}\\s]+")

    /** Screen text as an agent reads it: trimmed, spaces collapsed, at most [max] characters; null when nothing is left. */
    fun clean(raw: CharSequence?, max: Int = MAX_TEXT): String? {
        if (raw == null) return null
        val text = raw.toString().replace(SPACES, " ").trim()
        if (text.isEmpty()) return null
        return cap(text, max)
    }

    /** [text] cut to [max] characters with "…" at the end, never in the middle of a pair of surrogates. */
    fun cap(text: String, max: Int): String {
        if (text.length <= max) return text
        var end = max - 1
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end).trimEnd() + "…"
    }

    /** "Claude Code", "Claude Code and Codex", "A, B and C". */
    fun join(names: List<String>): String = when (names.size) {
        0 -> FALLBACK_NAME
        1 -> names[0]
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    // ---- what needs an OK ----------------------------------------------------

    /** Words on a button that send, post or pay. Matched as whole words, any case. */
    val SENSITIVE_WORDS = listOf(
        "send", "post", "publish", "tweet", "pay", "pay now", "buy", "buy now", "purchase", "order",
        "place order", "checkout", "check out", "transfer", "donate", "subscribe",
    )

    /** Parts of a view id that send, post or pay. */
    val SENSITIVE_ID_PARTS = listOf("send", "post", "publish", "pay", "buy", "checkout", "purchase")

    private val SENSITIVE = Regex(
        "(?<![\\p{L}\\p{N}])(" +
            SENSITIVE_WORDS.sortedByDescending { it.length }.joinToString("|") { it.split(' ').joinToString("\\s+") } +
            ")(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /** The sensitive word in [text], as written there, or null. */
    fun sensitiveWord(text: String?): String? = text?.let { SENSITIVE.find(it)?.value }

    /** Whether a view id looks like a send, post or pay button. */
    fun sensitiveId(id: String?): Boolean {
        val lower = id?.lowercase() ?: return false
        return SENSITIVE_ID_PARTS.any { it in lower }
    }

    /** Whether a press on something labelled [texts], with view [ids], needs the person's OK. */
    fun needsOk(texts: List<String>, ids: List<String>): Boolean =
        texts.any { sensitiveWord(it) != null } || ids.any { sensitiveId(it) }

    private val SEARCH_WORDS = listOf("search", "find", "query", "url", "address bar", "omnibox")

    /**
     * Whether Enter in a field goes to a search or an address rather than to a
     * person: its id, hint, class or description says search, find, query or
     * url, or it sits in a SearchView. What was typed in it never counts,
     * since a message can say "search" too.
     */
    fun isSearchField(id: String?, hint: String?, cls: String?, desc: String?, inSearchView: Boolean): Boolean {
        if (inSearchView) return true
        return listOfNotNull(id, hint, cls, desc).any { field ->
            val lower = field.lowercase().replace('_', ' ')
            SEARCH_WORDS.any { it in lower }
        }
    }

    // ---- the lines that ask -------------------------------------------------

    /** “text”, cut to [max]. */
    fun quote(text: String, max: Int = 40): String = "“" + cap(text, max) + "”"

    /** "Claude Code wants to tap “Send”". */
    fun pressTitle(agent: String, long: Boolean, label: String?): String {
        val verb = if (long) "long press" else "tap"
        return if (label.isNullOrBlank()) "$agent wants to $verb here" else "$agent wants to $verb ${quote(label)}"
    }

    fun enterTitle(agent: String): String = "$agent wants to press Enter"

    /** For agent.ask: "Claude Code wants to send a text to Sam". */
    fun askTitle(agent: String, action: String): String {
        var line = cap(action.replace(SPACES, " ").trim().trimEnd('.'), MAX_ACTION)
        if (line.isEmpty()) return "$agent wants your OK"
        // "Send a text" reads as "wants to send a text"; a name or an acronym keeps its capital.
        if (line.length > 1 && line[0].isUpperCase() && line[1].isLowerCase()) line = line[0].lowercaseChar() + line.substring(1)
        return "$agent wants to $line"
    }

    /** "in WhatsApp: “see you at 3”", or "in WhatsApp" with nothing nearby. */
    fun where(app: String, nearby: String?): String {
        val text = clean(nearby, MAX_NEARBY)
        return if (text == null) "in $app" else "in $app: “$text”"
    }

    fun againTitle(agent: String): String = "Let $agent use your phone again?"

    fun sessionTitle(agents: List<String>): String =
        join(agents) + if (agents.size > 1) " are using your phone" else " is using your phone"

    fun sessionText(computer: String): String =
        "From ${computer.trim().ifEmpty { "your computer" }}. Sending, posting and paying wait for your OK."
}
