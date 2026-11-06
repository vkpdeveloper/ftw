package com.vkpdeveloper.ftw.notifications

import android.app.NotificationManager
import android.os.Build

/**
 * The rules for "Hide notifications during Do Not Disturb", kept free of
 * Android services so they can be tested on their own. [DndHider] feeds them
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
     * How long a new notification stays before it can be hidden. Android
     * checks a sender against starred contacts just after posting, and a
     * notification snoozed before that check finishes never gets its answer.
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
        val postedAt: Long,
        /** FTW hid it before and it came back: DND already had its say, so no need to wait. */
        val wasHidden: Boolean,
    )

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
     * and summaries that still have a child showing. Android takes a group's
     * children along when its summary is snoozed, and drops its own automatic
     * summaries once their children are gone, so neither is hidden here.
     */
    fun decide(interruptionFilter: Int, shown: List<Shown>, ownPackage: String, nowMs: Long): Decision {
        if (!dndOn(interruptionFilter)) return Decision(emptyList(), null)
        fun silenced(n: Shown) = !n.allowedByDnd && !n.sticky && !n.isAutoSummary && n.packageName != ownPackage
        fun settling(n: Shown) = !n.wasHidden && nowMs - n.postedAt in 0 until SETTLE_MS
        fun hideable(n: Shown) = silenced(n) && !settling(n)
        val children = shown.filter { it.groupKey != null && !it.isSummary }.groupBy { it.groupKey }
        val hide = shown.filter { n -> hideable(n) && (!n.isSummary || children[n.groupKey].orEmpty().all(::hideable)) }
        val recheckAt = shown.filter { silenced(it) && settling(it) }.minOfOrNull { it.postedAt + SETTLE_MS }
        return Decision(hide.map { it.key }, recheckAt)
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
