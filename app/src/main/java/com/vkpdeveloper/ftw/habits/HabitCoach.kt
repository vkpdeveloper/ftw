package com.vkpdeveloper.ftw.habits

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.briefs.LifeAi
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * N90: why a habit slips, from its own history. Plain counting: a weekday
 * that is missed far more than the rest, and misses after late nights on
 * the phone. Shown on the habit's page and in the weekly review, never home.
 */
object HabitCoach {
    const val LOOKBACK_DAYS = 56
    private const val MIN_MISSES = 3
    private val WEEKDAYS = listOf("Mondays", "Tuesdays", "Wednesdays", "Thursdays", "Fridays", "Saturdays", "Sundays")

    /** [owed] maps each owed day (yyyy-MM-dd) to whether it was done. [lateNights] are days after a late night. */
    fun patterns(owed: Map<String, Boolean>, lateNights: Set<String>): List<String> = buildList {
        if (owed.size < 10) return@buildList
        val missRate = owed.count { !it.value }.toDouble() / owed.size
        owed.entries.groupBy { HabitDay.isoWeekday(it.key) }
            .mapNotNull { (day, entries) ->
                val missed = entries.count { !it.value }
                if (missed >= MIN_MISSES && missed.toDouble() / entries.size >= 0.6 && missed.toDouble() / entries.size >= missRate * 1.5) {
                    Triple(day, missed, entries.size)
                } else null
            }
            .maxByOrNull { it.second.toDouble() / it.third }
            ?.let { (day, missed, total) -> add("Often missed on ${WEEKDAYS[day - 1]} ($missed of $total)") }

        val after = owed.filterKeys { it in lateNights }
        val other = owed.filterKeys { it !in lateNights }
        val missedAfter = after.count { !it.value }
        if (missedAfter >= MIN_MISSES && other.isNotEmpty()) {
            val rateAfter = missedAfter.toDouble() / after.size
            val rateOther = other.count { !it.value }.toDouble() / other.size
            if (rateAfter >= 0.5 && rateAfter >= rateOther * 2) add("Missed more after late nights ($missedAfter of ${after.size})")
        }
    }

    /** Owed days in the lookback, from the same status the habit page draws. */
    fun owed(status: (String) -> HabitDayStatus, today: String): Map<String, Boolean> =
        (1..LOOKBACK_DAYS).map { HabitDay.addDays(today, -it) }.mapNotNull { day ->
            when (status(day)) {
                HabitDayStatus.DONE -> day to true
                HabitDayStatus.MISSED -> day to false
                else -> null
            }
        }.toMap()

    /** Patterns for one habit from its stored check-ins, the same way its page draws them. */
    suspend fun forHabit(context: Context, habitId: String, today: String, lateNights: Set<String>): List<String> {
        val (habit, checkIns) = HabitsRepository(context).history(habitId) ?: return emptyList()
        val tapped = checkIns.filter { it.type == HabitCheckInEntity.TYPE_TAPPED }.map { it.date }.toSet()
        val firstDone = tapped.minOrNull()
        return patterns(owed({ habit.statusOn(it, tapped, firstDone, today) }, today), lateNights)
    }

    /** Days whose night before had phone use between 00:30 and 4 am. Empty without usage access. */
    fun lateNights(context: Context, today: String): Set<String> {
        if (!PermissionStatus.isUsageStatsGranted(context)) return emptySet()
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val end = System.currentTimeMillis()
        val start = end - LOOKBACK_DAYS * 24L * 3_600_000L
        val usage = context.getSystemService(UsageStatsManager::class.java) ?: return emptySet()
        val events = runCatching { usage.queryEvents(start, end) }.getOrNull() ?: return emptySet()
        val days = HashSet<String>()
        val event = UsageEvents.Event()
        val calendar = Calendar.getInstance()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
            calendar.timeInMillis = event.timeStamp
            val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
            if (minute in 30 until 240) days += format.format(calendar.time)
        }
        return days.filter { it <= today }.toSet()
    }

    /** One line on what the "how it went" notes say, when AI may read tasks and habits. */
    suspend fun notesLine(context: Context, notes: List<String>): String? {
        if (notes.size < 3 || !AiGate.allows(context, AiScope.TASKS)) return null
        val text = LifeAi.text(
            context,
            "habit-notes",
            "These are short notes a person wrote after doing a habit. In one plain line of at most 14 words, say what seems to help or get in the way. No advice lists.",
            notes.take(20).joinToString("\n"),
            AiSurface.TASKS,
            AiTier.QUICK,
            timeoutMs = 15_000L,
        )
        return LifeAi.lines(text, 1).firstOrNull()
    }
}
