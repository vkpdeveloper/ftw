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

    // ---- Auto: what is the person's own step ---------------------------------
    //
    // Agents work in one mode, Auto: what the person asked their agent for
    // just happens, sending and posting included. A few steps stay the
    // person's, and the phone hands those to them instead of doing them.

    /** Why a step is the person's, as the agent and the person read it. */
    enum class Step(val what: String) {
        INSTALL("App installs and removals"),
        MONEY("Payments and purchases"),
        SECRET("Card numbers, PINs, CVVs and passwords"),
        SECURITY("Security, lock screen, accessibility, account and permission settings"),
    }

    /** Words on a button that pay or buy. Matched as whole words, any case. */
    val MONEY_WORDS = listOf(
        "pay", "pay now", "buy", "buy now", "purchase", "place order", "order now", "checkout", "check out",
        "send money", "transfer money", "donate",
    )

    /** Parts of a view id that pay or buy. */
    val MONEY_ID_PARTS = listOf("pay_button", "paybutton", "btn_pay", "buy_button", "buybutton", "btn_buy", "checkout", "purchase")

    val INSTALL_WORDS = listOf("install", "uninstall", "reinstall")

    /** Apps where every press installs, removes or grants something. */
    val PERSON_APPS = mapOf(
        "com.android.packageinstaller" to Step.INSTALL,
        "com.google.android.packageinstaller" to Step.INSTALL,
        "com.android.permissioncontroller" to Step.SECURITY,
        "com.google.android.permissioncontroller" to Step.SECURITY,
    )

    val SETTINGS_APPS = setOf("com.android.settings", "com.google.android.settings", "com.oplus.settings", "com.coloros.settings")

    /** In Settings, presses on these change security, lock, accessibility, accounts or permissions. */
    val SECURITY_WORDS = listOf(
        "security", "screen lock", "lock screen", "password", "pin", "pattern", "fingerprint", "face unlock", "biometric",
        "biometrics", "accessibility", "device admin", "device admin apps", "account", "accounts", "factory reset",
        "erase all data", "reset options", "developer options", "unknown apps", "install unknown apps", "permission",
        "permissions", "special app access", "remove account",
    )

    /** Words that name a field for a card number, its code or expiry, or a PIN. */
    val SECRET_FIELD_WORDS = listOf(
        "card number", "card no", "cardnumber", "card_number", "cvv", "cvc", "cvn", "security code", "expiry", "expiration",
        "mm/yy", "pin", "upi pin", "mpin", "aadhaar", "ssn", "social security",
    )

    private fun words(list: List<String>) = Regex(
        "(?<![\\p{L}\\p{N}])(" +
            list.sortedByDescending { it.length }.joinToString("|") { w -> w.split(' ').joinToString("[\\s_-]+") { Regex.escape(it) } } +
            ")(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    private val MONEY = words(MONEY_WORDS)
    private val INSTALL = words(INSTALL_WORDS)
    private val SECURITY = words(SECURITY_WORDS)
    private val SECRET_FIELD = words(SECRET_FIELD_WORDS)

    /** The pay or buy words in [text], as written there, or null. */
    fun moneyWord(text: String?): String? = text?.let { MONEY.find(it)?.value }

    /**
     * Whose step a press is: null when the agent goes ahead, else why it is
     * the person's. [pkg] is the app on screen; [texts] and [ids] are what
     * the press is on and inside.
     */
    fun pressStep(pkg: String?, texts: List<String>, ids: List<String>): Step? {
        PERSON_APPS[pkg]?.let { return it }
        if (texts.any { INSTALL.containsMatchIn(it) }) return Step.INSTALL
        if (texts.any { MONEY.containsMatchIn(it) } || ids.any { id -> MONEY_ID_PARTS.any { it in id.lowercase() } }) return Step.MONEY
        if (pkg in SETTINGS_APPS && texts.any { SECURITY.containsMatchIn(it) }) return Step.SECURITY
        return null
    }

    /** Whether a field's id, hint or description names a card number, its code or expiry, or a PIN. */
    fun isSecretField(vararg about: String?): Boolean = about.any { it != null && SECRET_FIELD.containsMatchIn(it.replace('_', ' ')) }

    /**
     * Whether [text] holds a payment card number: 13 to 19 digits, maybe
     * split by spaces or dashes, that pass the Luhn check.
     */
    fun hasCardNumber(text: String?): Boolean {
        if (text == null) return false
        return CARD.findAll(text).any { luhn(it.value.filter(Char::isDigit)) }
    }

    private val CARD = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)")

    private fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19 || digits.all { it == digits[0] }) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }

    /** Words on a button that send or post: counted, so a burst of sends pauses for the person. */
    val SEND_WORDS = listOf("send", "post", "publish", "tweet", "reply", "share")

    private val SEND = words(SEND_WORDS)

    fun isSend(texts: List<String>, ids: List<String>): Boolean =
        texts.any { SEND.containsMatchIn(it) } || ids.any { id -> listOf("send", "post", "publish").any { it in id.lowercase() } }

    /** More sends than this in [BURST_MS] pause for the person's OK. */
    const val BURST = 20
    const val BURST_MS = 60_000L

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

    /** "Claude Code has sent 20 messages in a minute". */
    fun burstTitle(agent: String): String = "$agent has sent $BURST messages in a minute"

    const val BURST_TEXT = "Allow it to keep going?"

    /** "Claude Code needs you on the phone". */
    fun stepTitle(agent: String): String = "$agent needs you on the phone"

    fun stepText(step: Step, app: String, label: String?): String {
        val what = if (label.isNullOrBlank()) "this step" else quote(label)
        return "${step.what} stay with you. Do $what in $app yourself. Your agent waits and goes on once it's done; tap Done if it doesn't notice."
    }

    /** An agent's own hand-off: its reason, then what Done does. */
    fun agentStepText(reason: String): String = "${reason.trimEnd('.')}. Tap Done when you've finished; your agent waits and goes on."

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

    /**
     * After Stop, how long a stopped agent that had no call in flight is still
     * told so: its next call in this time ends with [LinkAgent.STOPPED], which
     * the computer passes on as final rather than starting again. Calls in
     * flight end that way whenever they finish. It never grows; after it, a
     * call starts a new session without asking.
     */
    const val STOP_NOTICE_MS = 15_000L

    /** Whether a call now falls in the notice of a Stop pressed at [stoppedAt] (null: none). */
    fun stopNotice(stoppedAt: Long?, now: Long): Boolean = stoppedAt != null && now - stoppedAt in 0 until STOP_NOTICE_MS

    /**
     * Whether a call that began when the computer's Stop count was [began] was
     * in a Stop: the count is now [now]. Read in the same step as the notice,
     * so a Stop just after a call begins is never missed.
     */
    fun stoppedSince(began: Long, now: Long): Boolean = now > began

    fun sessionTitle(agents: List<String>): String =
        join(agents) + if (agents.size > 1) " are using your phone" else " is using your phone"

    fun sessionText(computer: String): String =
        "From ${computer.trim().ifEmpty { "your computer" }}. Installs, payments, card numbers and security settings stay with you."
}
