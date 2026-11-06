package com.vkpdeveloper.ftw.homeline

import android.content.Context
import androidx.core.content.edit
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTarget

/** What a home line is about. Each kind has its own switch in Settings > AI > Home line. */
enum class HomeLineKind(val id: String, val label: String) {
    EVENT("event", "Next event"),
    ORDER("order", "Orders and rides"),
    CALL("call", "Missed calls"),
    BILL("bill", "Bills due"),
    SPEND("spend", "Unusual spend"),
    WEEK("week", "Weekly review"),
}

/** What tapping the line does. */
sealed interface HomeLineTap {
    data class Open(val target: HomeTarget) : HomeLineTap
    data class Uri(val uri: String) : HomeLineTap
    data class App(val packageName: String) : HomeLineTap
    /** A markdown file in the FTW folder, shown in FTW. */
    data class Report(val uri: String) : HomeLineTap
    /** The SMS app opened on [number] with [text] typed in; the user taps send. */
    data class Message(val number: String, val text: String) : HomeLineTap
}

/** An extra choice in the line's long-press sheet, above Not now. */
data class HomeLineAction(val label: String, val tap: HomeLineTap)

/**
 * One candidate for the line. [id] is stable for the same thing (the same
 * bill, the same event) so "Not now" keeps it away until it [expiresAt].
 * Higher [priority] wins; ties go to what expires first.
 */
data class HomeLineItem(
    val id: String,
    val kind: HomeLineKind,
    val text: String,
    val priority: Int,
    val expiresAt: Long,
    val tap: HomeLineTap? = null,
    val more: List<HomeLineAction> = emptyList(),
)

/** A feature that may have something for the line right now. Called off the main thread. */
fun interface HomeLineSource {
    suspend fun items(context: Context, now: Long): List<HomeLineItem>
}

object HomeLineRules {
    fun pick(items: List<HomeLineItem>, hidden: Map<String, Long>, off: Collection<String>, now: Long): HomeLineItem? =
        items
            .filter { it.expiresAt > now && it.kind.id !in off && (hidden[it.id] ?: 0L) <= now }
            .sortedWith(compareByDescending<HomeLineItem> { it.priority }.thenBy { it.expiresAt })
            .firstOrNull()
}

/**
 * At most one quiet line above the dock, in the Now playing slot. Only with
 * AI on: people with AI off keep today's home. Sources add themselves in
 * [sources]; nothing here knows what a bill or an event is.
 */
object HomeLines {
    private const val FILE = "home_line"

    val sources: List<HomeLineSource> = listOf(
        EventLine,
        OrderLine,
        CallLine,
        com.vkpdeveloper.ftw.finance.insights.BillsLine,
        com.vkpdeveloper.ftw.finance.insights.SpendLine,
        com.vkpdeveloper.ftw.briefs.WeekLine,
    )

    suspend fun current(context: Context, now: Long = System.currentTimeMillis()): HomeLineItem? {
        if (!AiGate.isOn(context)) return null
        val off = Prefs(context).lifeConfig.homeLineOff
        val items = sources.flatMap { source ->
            if (source is KindSource && source.kind.id in off) emptyList()
            else runCatching { source.items(context, now) }.getOrDefault(emptyList())
        }
        return HomeLineRules.pick(items, hidden(context, now), off, now)
    }

    /** "Not now": this one item stays away until it would have expired anyway. */
    fun notNow(context: Context, item: HomeLineItem, now: Long = System.currentTimeMillis()) {
        val kept = hidden(context, now) + (item.id to item.expiresAt)
        file(context).edit {
            clear()
            kept.forEach { (id, until) -> putLong(id, until) }
        }
    }

    /** "Never show this kind": a setting, so it goes to config.json. */
    fun turnOff(context: Context, kind: HomeLineKind) {
        val prefs = Prefs(context)
        val life = prefs.lifeConfig
        if (kind.id !in life.homeLineOff) prefs.lifeConfig = life.copy(homeLineOff = life.homeLineOff + kind.id)
    }

    fun setOn(context: Context, kind: HomeLineKind, on: Boolean) {
        val prefs = Prefs(context)
        val life = prefs.lifeConfig
        prefs.lifeConfig = life.copy(homeLineOff = if (on) life.homeLineOff - kind.id else (life.homeLineOff + kind.id).distinct())
    }

    private fun hidden(context: Context, now: Long): Map<String, Long> =
        file(context).all.mapNotNull { (id, until) -> (until as? Long)?.takeIf { it > now }?.let { id to it } }.toMap()

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

/** A source with one kind, so a kind that is off is never even computed. */
interface KindSource : HomeLineSource {
    val kind: HomeLineKind
}
