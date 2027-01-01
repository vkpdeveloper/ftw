package com.vkpdeveloper.ftw.homeline

import android.app.PendingIntent
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.nowplaying.NowPlayingSession
import org.json.JSONObject

/** The kinds of line home can show above the dock. Each one has its own switch. */
enum class HomeLineKind { MUSIC, EVENT, ORDER, LIVE }

val Prefs.lineKindsOn: Set<HomeLineKind>
    get() = buildSet {
        if (nowPlayingEnabled) add(HomeLineKind.MUSIC)
        if (eventLineEnabled) add(HomeLineKind.EVENT)
        if (ordersLineEnabled) add(HomeLineKind.ORDER)
        if (liveLineEnabled) add(HomeLineKind.LIVE)
    }

fun Prefs.setLineKindOn(kind: HomeLineKind, on: Boolean) = when (kind) {
    HomeLineKind.MUSIC -> nowPlayingEnabled = on
    HomeLineKind.EVENT -> eventLineEnabled = on
    HomeLineKind.ORDER -> ordersLineEnabled = on
    HomeLineKind.LIVE -> liveLineEnabled = on
}

/** One thing home could show on its line. */
sealed interface HomeLine {
    /** Stable while the item lives, so the pager keeps its place as text changes. */
    val id: String
    val kind: HomeLineKind

    /** Changes when the item changes, so "Not now" lets a changed item back in. */
    val hideKey: String

    /** Newer or sooner first among lines of the same rank. */
    val recency: Long
}

data class MusicLine(val session: NowPlayingSession) : HomeLine {
    override val id = "music:${session.controller.packageName}"
    override val kind = HomeLineKind.MUSIC
    override val hideKey = "$id:${session.track?.title}"
    override val recency = 0L
    val playing get() = session.track?.playing == true
}

data class EventLine(
    val eventId: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val location: String,
) : HomeLine {
    override val id = "event:$eventId:$begin"
    override val kind = HomeLineKind.EVENT
    override val hideKey = id
    override val recency = -begin
}

/** A live notification from another app: a ride, a delivery, an upload, a running task. */
data class LiveLine(
    val key: String,
    val packageName: String,
    val appLabel: String,
    override val kind: HomeLineKind,
    val title: String,
    val status: String,
    /** 0-100 when the notification shows a progress bar with an end. */
    val percent: Int?,
    val contentIntent: PendingIntent?,
    val postTime: Long,
) : HomeLine {
    override val id = "live:$key"
    override val hideKey = "$id:$title:$status"
    override val recency = postTime
}

object HomeLines {
    /** An event this close, or already started, outranks everything but rides and orders. */
    const val EVENT_SOON_MS = 30 * 60_000L

    /** Lower shows first. Rides and orders are the most time critical; a later event the least. */
    fun rank(line: HomeLine, now: Long): Int = when (line) {
        is LiveLine -> if (line.kind == HomeLineKind.ORDER) 0 else 2
        is EventLine -> if (line.begin - now <= EVENT_SOON_MS) 1 else 4
        is MusicLine -> if (line.playing) 3 else 5
    }

    /** What home shows, in page order: kinds that are on, minus "Not now", by rank. */
    fun arrange(
        lines: List<HomeLine>,
        kindsOn: Set<HomeLineKind>,
        hidden: Map<String, Long>,
        now: Long,
    ): List<HomeLine> = lines
        .filter { it.kind in kindsOn && !NotNow.isHidden(hidden, it.hideKey, now) }
        .sortedWith(compareBy<HomeLine> { rank(it, now) }.thenByDescending { it.recency })
}

/**
 * "Not now" hides one item until it changes (a new [HomeLine.hideKey]) or
 * its time passes. Entries end on their own after [MAX_MS] so the map
 * never grows. Pure state: kept in Prefs, never in config.json.
 */
object NotNow {
    const val MAX_MS = 12 * 60 * 60_000L

    fun isHidden(hidden: Map<String, Long>, key: String, now: Long): Boolean = (hidden[key] ?: 0L) > now

    fun hide(hidden: Map<String, Long>, key: String, until: Long, now: Long): Map<String, Long> =
        hidden.filterValues { it > now } + (key to until.coerceAtMost(now + MAX_MS))

    /** Events hide until they end; everything else until it changes. */
    fun untilFor(line: HomeLine, now: Long): Long = when (line) {
        is EventLine -> line.end
        else -> now + MAX_MS
    }

    fun decode(raw: String): Map<String, Long> {
        if (raw.isBlank()) return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return json.keys().asSequence().associateWith { json.optLong(it) }
    }

    fun encode(hidden: Map<String, Long>): String = JSONObject(hidden).toString()

    fun hide(prefs: Prefs, line: HomeLine, now: Long = System.currentTimeMillis()) {
        prefs.homeLineNotNow = encode(hide(decode(prefs.homeLineNotNow), line.hideKey, untilFor(line, now), now))
    }
}
