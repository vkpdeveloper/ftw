package com.vkpdeveloper.ftw.link

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * A step handed to the person, and how its end is told apart from the person
 * just looking elsewhere. Pure, so it can be tested without a phone.
 *
 * Every hand-off ends on the notification's Done or Cancel. Besides that:
 * - An install ends when Android adds, updates or removes an app.
 * - A system dialog (the installer, a permission prompt) ends once it closes.
 * - A step in an app (a PIN, password, card number or code to type; a Pay
 *   button; a security setting; anything an agent hands over) ends only
 *   while that app is in front: the field it was handed on is gone, the
 *   button's words are gone, or most of the screen changed. Leaving the app,
 *   say to read a code in Messages, never ends it.
 */
object AgentHandOff {
    /** A screen-based end has to hold this long, so a redraw or the keyboard coming up doesn't count. */
    const val SETTLE_MS = 800L
    /** A system dialog away this long counts as closed. */
    const val AWAY_MS = 1_200L
    /** Below this share of the hand-off screen's words still showing, the screen has changed. */
    const val SAME_SHARE = 0.4
    private const val MIN_WORDS = 3
    private const val FIELD_SLACK_PX = 60

    enum class Kind(val what: String) {
        INSTALL("an app install or removal"),
        MONEY("a payment"),
        SECRET("a PIN, password, card number or code"),
        SECURITY("a security setting"),
        AGENT("a step the agent handed over"),
        ;

        companion object {
            fun of(step: AgentRules.Step): Kind = when (step) {
                AgentRules.Step.INSTALL -> INSTALL
                AgentRules.Step.MONEY -> MONEY
                AgentRules.Step.SECRET -> SECRET
                AgentRules.Step.SECURITY -> SECURITY
            }
        }
    }

    /** A text field, as it was when the step was handed over. */
    data class Field(val id: String?, val hint: String?, val bounds: Rect) {
        fun matches(other: Field): Boolean {
            if (!id.isNullOrEmpty()) return id == other.id
            if (!hint.isNullOrEmpty() && hint != other.hint) return false
            // No id: the same width, near the same place (the keyboard can move it up).
            return kotlin.math.abs(bounds.width() - other.bounds.width()) <= FIELD_SLACK_PX &&
                kotlin.math.abs(bounds.centerX() - other.bounds.centerX()) <= FIELD_SLACK_PX
        }

        companion object {
            fun of(node: AccessibilityNodeInfo): Field {
                val rect = Rect().also { node.getBoundsInScreen(it) }
                val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) node.hintText?.toString() else null
                return Field(node.viewIdResourceName?.takeIf { it.isNotEmpty() }, hint?.takeIf { it.isNotBlank() }, rect)
            }
        }
    }

    /** What the screen shows: its app, the words outside text fields, and the text fields. */
    data class Look(val pkg: String, val words: Set<String>, val fields: List<Field>) {
        fun says(text: String): Boolean = words.any { it.contains(text, ignoreCase = true) }
    }

    /** How a hand-off ended: done (the person said so, or Android did), cancelled, or the screen changed. */
    data class End(val why: String, val what: String)

    class Given(
        val id: Int,
        val kind: Kind,
        val pkg: String,
        /** Words on the button or field the step is about, or the agent's "done when this is gone". */
        val label: String?,
        val field: Field?,
        /** The screen's words when it was handed over. */
        val words: Set<String>,
        /** A system dialog (installer, permission prompt) rather than a screen in an app. */
        val dialog: Boolean,
    ) {
        /** Set by Android's app broadcasts, for an install. */
        @Volatile var installed: String? = null

        /** "done" or "cancelled", from the notification. */
        @Volatile var answer: String? = null

        /** When the screen-based end was first seen, or 0; and since when the dialog was away. */
        var seenSince = 0L
        var awaySince = 0L
    }

    /** Whether an end is being timed ([SETTLE_MS], [AWAY_MS]) and needs another look soon, even if nothing more changes. */
    fun settling(given: Given): Boolean = given.seenSince != 0L || given.awaySince != 0L

    /** Whether the step has ended, given the app in front and the screen (null when it can't be read). */
    fun judge(given: Given, front: String?, look: Look?, now: Long): End? {
        given.answer?.let { return End(it, if (it == "done") "the person tapped Done" else "the person tapped Cancel") }
        given.installed?.let { return End("done", it) }
        if (given.kind == Kind.INSTALL && !given.dialog) return null
        if (front == null) return settle(given, null, now)
        if (front != given.pkg) {
            given.seenSince = 0L
            if (!given.dialog) return null
            if (given.awaySince == 0L) given.awaySince = now
            return if (now - given.awaySince >= AWAY_MS) End("changed", "the dialog closed") else null
        }
        given.awaySince = 0L
        return settle(given, look?.let { changed(given, it) }, now)
    }

    private fun settle(given: Given, what: String?, now: Long): End? {
        if (what == null) {
            given.seenSince = 0L
            return null
        }
        if (given.seenSince == 0L) given.seenSince = now
        return if (now - given.seenSince >= SETTLE_MS) End("changed", what) else null
    }

    /** What shows the step's screen has moved on, or null while it hasn't. */
    private fun changed(given: Given, look: Look): String? {
        given.field?.let { field ->
            return if (look.fields.none { field.matches(it) }) "the field it was on is gone, so the screen moved on" else null
        }
        given.label?.let { label ->
            return if (!look.says(label)) "“$label” is gone from the screen" else null
        }
        if (given.words.size < MIN_WORDS || look.words.isEmpty()) return null
        val same = given.words.count { it in look.words }.toDouble() / given.words.size
        return if (same < SAME_SHARE) "the screen changed" else null
    }
}
