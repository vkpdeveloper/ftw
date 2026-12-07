package com.vkpdeveloper.ftw.notifications

import android.app.NotificationManager
import android.os.Build

/**
 * The rules for "Hide notifications during Do Not Disturb", kept free of
 * Android services so they can be tested on their own. [NotificationHider] feeds them
 * what is in the shade and does the hiding.
 */
object DndHiding {

    /**
     * Hiding needs a way to bring a snoozed notification back early, and only
     * Android 11+ lets a listener re-snooze one that is already snoozed.
     */
    const val MIN_SDK = Build.VERSION_CODES.R

    /**
     * Each hide is a snooze that ends at the next 10-minute mark. While FTW is
     * running it brings them back itself when DND ends; this is only the
     * longest they stay away if it isn't.
     */
    const val HIDE_CHUNK_MS = 10 * 60_000L

    /** A snooze shorter than this rolls over to the following mark instead. */
    const val MIN_HIDE_MS = 60_000L

    /**
     * How long a new notification stays when its sender could still get it
     * through DND. Android checks a sender against contacts just after
     * posting, and a notification snoozed before that check finishes never
     * gets its answer. Everything else is hidden the moment it arrives.
     */
    const val SETTLE_MS = 2_000L

    data class Shown(
        val key: String,
        val packageName: String,
        /** Null when the notification is not part of a group. */
        val groupKey: String?,
        val isSummary: Boolean,
        /** The summary Android adds on its own when an app posts several ungrouped notifications. */
        val isAutoSummary: Boolean,
        /** Ongoing, a foreground service, can't be cleared, or a media player. */
        val sticky: Boolean,
        /** `Ranking.matchesInterruptionFilter()`: DND lets this one through. */
        val allowedByDnd: Boolean,
        /** DND already keeps it out of the shade and status bar ("No visuals" in Android's DND settings). */
        val hiddenByAndroid: Boolean,
        /**
         * The SMS app's notification with a code in it. The user wants that code, and
         * the app's later messages in that conversation only reach FTW while it shows.
         */
        val showsCode: Boolean,
        /** The people Android checks against contacts: `tel:`, `mailto:`, contact or `name:` URIs. */
        val people: List<String>,
        val postedAt: Long,
        /** FTW hid it before and it came back: DND already had its say, so no need to wait. */
        val wasHidden: Boolean,
    )

    /** How a sender stands with the user's contacts, the way Android ranks it for DND. */
    enum class Sender { STRANGER, CONTACT, STARRED }

    /**
     * Who DND lets through by sender: a `Policy.PRIORITY_SENDERS_*` value for
     * calls and for messages, or null when that kind isn't allowed at all.
     */
    data class SenderRules(val callsFrom: Int?, val messagesFrom: Int?)

    /** [recheckAt] is when a notification still settling can be looked at again. */
    data class Decision(val hide: List<String>, val recheckAt: Long?)

    fun dndOn(interruptionFilter: Int): Boolean = when (interruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_PRIORITY,
        NotificationManager.INTERRUPTION_FILTER_ALARMS,
        NotificationManager.INTERRUPTION_FILTER_NONE -> true
        else -> false
    }

    /**
     * What to hide: what DND would silence, minus anything ongoing, FTW's own,
     * what Android already hides, SMS codes, and summaries that still have a
     * child showing. Android takes a group's children along when its summary is
     * snoozed, and drops its own automatic summaries once their children are
     * gone, so neither is hidden here.
     *
     * [lookUp] is FTW's own contact check of a notification's people, null
     * when it can't read contacts. It only runs for new notifications whose
     * sender could matter.
     */
    fun decide(
        interruptionFilter: Int,
        rules: SenderRules?,
        shown: List<Shown>,
        ownPackage: String,
        nowMs: Long,
        lookUp: (people: List<String>) -> Sender?,
    ): Decision {
        if (!dndOn(interruptionFilter)) return Decision(emptyList(), null)
        fun silenced(n: Shown) =
            !n.allowedByDnd && !n.hiddenByAndroid && !n.showsCode && !n.sticky && !n.isAutoSummary && n.packageName != ownPackage
        val settling = shown.filter { n ->
            silenced(n) && !n.wasHidden && nowMs - n.postedAt in 0 until SETTLE_MS &&
                mayPassOnSender(interruptionFilter, rules, n.people, lookUp)
        }.toSet()
        val hide = keepingGroups(shown) { silenced(it) && it !in settling }
        return Decision(hide, settling.minOfOrNull { it.postedAt + SETTLE_MS })
    }

    /**
     * The keys of [shown] that are [hideable], minus summaries that still have
     * a child showing: snoozing a summary takes its whole group with it.
     */
    fun keepingGroups(shown: List<Shown>, hideable: (Shown) -> Boolean): List<String> {
        val children = shown.filter { it.groupKey != null && !it.isSummary }.groupBy { it.groupKey }
        return shown
            .filter { n -> hideable(n) && (!n.isSummary || children[n.groupKey].orEmpty().all(hideable)) }
            .map { it.key }
    }

    /**
     * Whether Android could still let a silenced notification through once
     * its contact check lands. Only the sender can change its answer after
     * posting, and only when DND lets in calls or messages from contacts or
     * starred contacts. Repeat callers, conversations and apps allowed
     * through are all settled before posting.
     */
    fun mayPassOnSender(
        interruptionFilter: Int,
        rules: SenderRules?,
        people: List<String>,
        lookUp: (people: List<String>) -> Sender?,
    ): Boolean {
        if (interruptionFilter != NotificationManager.INTERRUPTION_FILTER_PRIORITY || people.isEmpty()) return false
        if (rules == null) return true
        if (!rules.callsFrom.dependsOnContacts() && !rules.messagesFrom.dependsOnContacts()) return false
        val sender = lookUp(people) ?: return true
        return rules.callsFrom.lets(sender) || rules.messagesFrom.lets(sender)
    }

    private fun Int?.dependsOnContacts() =
        this == NotificationManager.Policy.PRIORITY_SENDERS_CONTACTS || this == NotificationManager.Policy.PRIORITY_SENDERS_STARRED

    private fun Int?.lets(sender: Sender) = when (this) {
        NotificationManager.Policy.PRIORITY_SENDERS_CONTACTS -> sender != Sender.STRANGER
        NotificationManager.Policy.PRIORITY_SENDERS_STARRED -> sender == Sender.STARRED
        // Anyone, or no one: the answer was already final when it was posted.
        else -> false
    }

    /**
     * How long to snooze for so every hidden notification comes back at the
     * same mark. They then return together, in one wake-up, instead of one by one.
     */
    fun hideFor(nowMs: Long): Long {
        val untilMark = HIDE_CHUNK_MS - nowMs.mod(HIDE_CHUNK_MS)
        return if (untilMark < MIN_HIDE_MS) untilMark + HIDE_CHUNK_MS else untilMark
    }
}
