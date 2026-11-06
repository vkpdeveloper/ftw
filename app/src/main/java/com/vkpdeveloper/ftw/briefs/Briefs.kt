package com.vkpdeveloper.ftw.briefs

import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.homeline.CalendarReader
import com.vkpdeveloper.ftw.homeline.EventRules
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import android.content.Context
import androidx.core.content.edit
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.insights.MoneyInsights
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.HealthSleep
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.screens.settings.formatAmount
import kotlinx.coroutines.flow.first
import java.util.Calendar

/** What a brief can say, gathered in code. The model only rewords it. */
data class DayFacts(
    val events: String? = null,
    val openTasks: List<String> = emptyList(),
    val doneTasks: Int = 0,
    val habitsLeft: List<String> = emptyList(),
    val habitsDone: Int = 0,
    val bills: List<String> = emptyList(),
    val pace: String? = null,
    val spentToday: Double = 0.0,
    val deepMinutesToday: Int = 0,
    val sleep: String? = null,
)

object BriefLines {
    const val MAX = 5

    fun morning(f: DayFacts): List<String> = buildList {
        f.events?.let(::add)
        when (f.openTasks.size) {
            0 -> Unit
            1 -> add("1 task today: ${f.openTasks[0]}")
            else -> add("${f.openTasks.size} tasks today: ${f.openTasks.take(3).joinToString(", ")}")
        }
        if (f.habitsLeft.isNotEmpty()) add("Habits: ${f.habitsLeft.take(4).joinToString(", ")}")
        addAll(f.bills.take(2))
        f.pace?.let(::add)
        f.sleep?.let(::add)
    }.take(MAX)

    fun evening(f: DayFacts): List<String> = buildList {
        val total = f.doneTasks + f.openTasks.size
        if (total > 0) add("${f.doneTasks} of $total tasks done")
        if (f.habitsDone + f.habitsLeft.size > 0) {
            add(if (f.habitsLeft.isEmpty()) "Every habit done" else "Habits left: ${f.habitsLeft.joinToString(", ")}")
        }
        if (f.deepMinutesToday > 0) add("${minutes(f.deepMinutesToday)} in deep mode")
        if (f.spentToday > 0) add("Spent ${formatAmount(f.spentToday)} today")
    }.take(MAX)

    fun minutes(total: Int): String = when {
        total < 60 -> "$total min"
        total % 60 == 0 -> "${total / 60} h"
        else -> "${total / 60} h ${total % 60} min"
    }

    const val INSTRUCTIONS =
        "Reword each line of the user's brief so it reads warm and short. Keep every fact, number and name. " +
            "One line per input line, same order, at most 70 characters each. No greeting, no bullets, no emoji, no dashes as punctuation."
}

object DayFactsLoader {
    suspend fun load(context: Context, now: Long = System.currentTimeMillis()): DayFacts {
        val tasks = runCatching { TasksRepository(context).todayTasks() }.getOrDefault(emptyList()).filter { it.isActive }
        val habits = runCatching { HabitsRepository(context).snapshotForHome() }.getOrDefault(emptyList())
        val due = habits.filter { it.display.canTapToday || it.display.isDoneToday }
        val bills = runCatching { MoneyInsights.billsDue(context, now, withinDays = 2) }.getOrDefault(emptyList())
        val pace = runCatching { MoneyInsights.monthPace(context, now) }.getOrNull()
        val spent = runCatching {
            SpentsDatabase.getInstance(context).spentsDao().observeDailySpend(SpentsCalendar.today()).first()
        }.getOrDefault(0.0)
        val events = if (Prefs(context).lifeConfig.homeLineOff.contains(HomeLineKind.EVENT.id)) null
        else runCatching { EventRules.dayLine(CalendarReader.today(context, now)) }.getOrNull()
        val sleep = if (Prefs(context).lifeConfig.briefSleep) HealthSleep.briefLine(context) else null
        return DayFacts(
            events = events,
            openTasks = tasks.filter { !it.done }.sortedBy { it.order }.map { it.text },
            doneTasks = tasks.count { it.done },
            habitsLeft = due.filter { !it.display.isDoneToday }.map { it.definition.name },
            habitsDone = due.count { it.display.isDoneToday },
            bills = bills.map { MoneyInsights.billLine(it, now) },
            pace = pace?.let(MoneyInsights::paceLine),
            spentToday = spent,
            deepMinutesToday = deepMinutesToday(context, now),
            sleep = sleep,
        )
    }

    private fun deepMinutesToday(context: Context, now: Long): Int {
        val today = SpentsCalendar.today()
        val recorded = runCatching { DeepModeManager.readSessions(context) }.getOrDefault(emptyList())
            .filter { it.startedAt.startsWith(today) }
            .sumOf { it.totalMinutes }
        val prefs = Prefs(context)
        val running = if (prefs.deepModeActive && prefs.deepModeStartedAt > 0) ((now - prefs.deepModeStartedAt) / 60_000).toInt() else 0
        return recorded + running
    }
}

/** Which brief already showed today. Pure state, never in config.json. */
object BriefState {
    private const val FILE = "briefs"

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun shownOn(context: Context, kind: String): String = file(context).getString(kind, "").orEmpty()

    fun markShown(context: Context, kind: String, day: String) = file(context).edit { putString(kind, day) }

    fun string(context: Context, key: String): String = file(context).getString(key, "").orEmpty()

    fun putString(context: Context, key: String, value: String) = file(context).edit { putString(key, value) }
}

/** N51: the first home open after the morning time, before noon, with AI on. */
object MorningBrief {
    const val KIND = "morning"
    private const val NOON = 12 * 60

    fun due(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!AiGate.isOn(context)) return false
        val life = Prefs(context).lifeConfig
        if (!life.morningBrief) return false
        val minute = minuteOfDay(now)
        return minute >= life.morningFrom && minute < maxOf(NOON, life.morningFrom + 60) &&
            BriefState.shownOn(context, KIND) != SpentsCalendar.today()
    }

    suspend fun lines(context: Context): List<String> {
        val facts = DayFactsLoader.load(context)
        val plain = BriefLines.morning(facts)
        if (plain.isEmpty()) return emptyList()
        val scopes = listOfNotNull(
            AiScope.TASKS,
            AiScope.MONEY,
            AiScope.CALENDAR.takeIf { facts.events != null },
            AiScope.HEALTH.takeIf { facts.sleep != null },
        )
        if (!LifeAi.allows(context, *scopes.toTypedArray())) return plain
        val worded = LifeAi.lines(LifeAi.text(context, "morning", BriefLines.INSTRUCTIONS, plain.joinToString("\n")), BriefLines.MAX)
        return if (worded.size == plain.size) worded else plain
    }
}

/** N52: at the evening time, from a notification or the first home open after it. */
object EveningWrap {
    const val KIND = "evening"

    fun due(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!AiGate.isOn(context)) return false
        val life = Prefs(context).lifeConfig
        return life.eveningWrap && minuteOfDay(now) >= life.eveningAt &&
            BriefState.shownOn(context, KIND) != SpentsCalendar.today()
    }
}

fun minuteOfDay(at: Long): Int = Calendar.getInstance().apply { timeInMillis = at }.let {
    it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
}
