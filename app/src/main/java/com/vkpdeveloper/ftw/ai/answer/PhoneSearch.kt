package com.vkpdeveloper.ftw.ai.answer

import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.actions.NotificationTools
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.index.IndexText
import com.vkpdeveloper.ftw.notifications.history.HistoryNote
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Search my stuff (N28): what was said in notifications kept on this phone,
 * as drawer rows below apps, "WhatsApp, Priya, Tue 9:12 pm". Local only, and
 * only while notification history is on.
 */
object PhoneSearch {
    private const val DAYS = 30
    private const val ROWS = 3

    suspend fun notifications(context: Context, query: String, now: Long = System.currentTimeMillis()): List<SearchResult.AppAction> {
        if (!NotificationHistory.isRecording(context)) return emptyList()
        val pm = context.packageManager
        val labels = mutableMapOf<String, String>()
        val terms = IndexText.terms(query)
        return NotificationHistory.recent(context, now - DAYS * DAY_MS, 500)
            .filter { NotificationTools.matches(it, query) }
            .distinctBy { it.text }
            .mapNotNull { note ->
                val open = pm.getLaunchIntentForPackage(note.pkg) ?: return@mapNotNull null
                val app = labels.getOrPut(note.pkg) {
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(note.pkg, 0)).toString() }.getOrDefault(note.pkg)
                }
                SearchResult.AppAction(
                    IndexText.snippet(note.text, terms, width = 60),
                    line(app, note, now, ZoneId.systemDefault()),
                    note.pkg,
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    SearchResult.AppAction.Source.DEEPLINK,
                )
            }
            .take(ROWS)
    }

    /** "WhatsApp, Priya, Tue 9:12 pm": the app, who, and when (time today, weekday this week, else date). */
    internal fun line(app: String, note: HistoryNote, now: Long, zone: ZoneId): String {
        val at = Instant.ofEpochMilli(note.postedAt).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(at.toLocalDate(), today)
        val pattern = when {
            days == 0L -> "h:mm a"
            days < 7 -> "EEE h:mm a"
            else -> "d MMM"
        }
        val time = at.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)).replace("AM", "am").replace("PM", "pm")
        val who = note.sender.ifBlank { note.conversation }.takeIf { it.isNotBlank() && it != app }
        return listOfNotNull(app, who, time).joinToString(", ")
    }

    private const val DAY_MS = 24 * 60 * 60 * 1000L
}
