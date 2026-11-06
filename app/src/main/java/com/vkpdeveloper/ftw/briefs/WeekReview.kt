package com.vkpdeveloper.ftw.briefs

import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitCoach
import android.content.Context
import android.net.Uri
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.insights.MoneyInsights
import com.vkpdeveloper.ftw.habits.HabitDayStatus
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.usageStats.EventLogWrapper
import com.vkpdeveloper.ftw.homeline.HomeLineItem
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.homeline.HomeLineTap
import com.vkpdeveloper.ftw.homeline.KindSource
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.screens.settings.formatAmount
import com.vkpdeveloper.ftw.wellbeing.WhatForStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One week's numbers, all computed on the phone. */
data class WeekNumbers(
    val id: String,
    val title: String,
    val screenMinutes: Int?,
    val lastWeekScreenMinutes: Int?,
    val topApps: List<Pair<String, Int>>,
    val deepMinutes: Int,
    val deepSessions: Int,
    val habits: List<Triple<String, Int, Int>>,
    val tasksDone: Int,
    val tasksTotal: Int,
    val spent: Double,
    val topCategories: List<Pair<String, Double>>,
    /** N90: "Read: Often missed on Fridays (3 of 4)". */
    val habitPatterns: List<String> = emptyList(),
)

/** N79: one concrete change from a fixed menu, applied in one tap. */
data class TryThis(val action: String, val packageName: String, val label: String) {
    val text: String
        get() = when (action) {
            ASK -> "Ask what for before $label"
            else -> "Ask \"Still on purpose?\" after 20 min in $label"
        }

    fun encode() = "$action|$packageName|$label"

    companion object {
        const val ASK = "ask_what_for"
        const val PURPOSE = "still_on_purpose"

        fun decode(text: String): TryThis? = text.split('|').takeIf { it.size == 3 }?.let { TryThis(it[0], it[1], it[2]) }
    }
}

/**
 * N53 and N79: on Sunday evening, reports/week-2026-45.md in the FTW folder
 * with the week's numbers, a short story of it (Thinking model, AI on only)
 * and one thing to try. A home line opens it until Monday ends.
 */
object WeekReview {
    private const val DAY = 24 * 60 * 60_000L
    private const val READY_KEY = "week_ready"
    private const val TRY_KEY = "week_try"
    private const val SUNDAY_EVENING = 18 * 60

    /** Monday 00:00 of the week [at] is in. */
    fun weekStart(at: Long): Long = Calendar.getInstance().apply {
        timeInMillis = at
        firstDayOfWeek = Calendar.MONDAY
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        val back = (get(Calendar.DAY_OF_WEEK) + 5) % 7
        add(Calendar.DAY_OF_YEAR, -back)
    }.timeInMillis

    /** "2026-45" (ISO week). */
    fun weekId(at: Long): String = Calendar.getInstance(Locale.UK).apply {
        minimalDaysInFirstWeek = 4
        firstDayOfWeek = Calendar.MONDAY
        timeInMillis = at
    }.let { "%04d-%02d".format(it.getWeekYear(), it.get(Calendar.WEEK_OF_YEAR)) }

    /** The week to write now: this week from Sunday evening, last week on Monday. */
    fun dueWeek(now: Long): Long? {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        return when (c.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SUNDAY -> if (minuteOfDay(now) >= SUNDAY_EVENING) weekStart(now) else null
            Calendar.MONDAY -> weekStart(now) - 7 * DAY
            else -> null
        }
    }

    /** Writes the due week's file once. Returns its uri, or null when nothing is due or it can't be written. */
    suspend fun writeIfDue(context: Context, now: Long = System.currentTimeMillis()): Uri? = withContext(Dispatchers.IO) {
        if (!AiGate.isOn(context) || !Prefs(context).lifeConfig.weeklyReview) return@withContext null
        val start = dueWeek(now) ?: return@withContext null
        val id = weekId(start)
        ready(context)?.takeIf { it.first == id }?.let { return@withContext it.second }
        val numbers = numbers(context, start, minOf(now, start + 7 * DAY))
        val tryThis = tryThis(context, numbers)
        // The story reads tasks, habits and money: only when What AI can use allows all three.
        val story = if (!LifeAi.allows(context, AiScope.TASKS, AiScope.MONEY)) null else LifeAi.lines(
            LifeAi.text(
                context,
                key = "week",
                instructions = STORY_INSTRUCTIONS,
                input = markdown(numbers, null, null),
                surface = AiSurface.BACKGROUND,
                tier = AiTier.THINKING,
                timeoutMs = 60_000L,
            ),
            max = 4,
        ).takeIf { it.isNotEmpty() }?.joinToString(" ")
        val uri = write(context, "week-$id.md", markdown(numbers, story, tryThis)) ?: return@withContext null
        BriefState.putString(context, READY_KEY, "$id|$uri")
        BriefState.putString(context, TRY_KEY, tryThis?.encode().orEmpty())
        uri
    }

    fun ready(context: Context): Pair<String, Uri>? =
        BriefState.string(context, READY_KEY).split('|', limit = 2).takeIf { it.size == 2 }?.let { it[0] to Uri.parse(it[1]) }

    fun pendingTry(context: Context): TryThis? = TryThis.decode(BriefState.string(context, TRY_KEY))

    fun applyTry(context: Context, tryThis: TryThis) {
        when (tryThis.action) {
            TryThis.ASK -> WhatForStore(context).setAsked(tryThis.packageName, true)
            TryThis.PURPOSE -> {
                val prefs = Prefs(context)
                val life = prefs.lifeConfig
                prefs.lifeConfig = life.copy(purposeCheck = life.purposeCheck + (tryThis.packageName to 20))
            }
        }
        BriefState.putString(context, TRY_KEY, "")
    }

    suspend fun numbers(context: Context, start: Long, end: Long): WeekNumbers {
        val labels = appLabels(context)
        val screen = screenByApp(context, start, end)
        val lastWeek = screenByApp(context, start - 7 * DAY, start)
        val sessions = runCatching { DeepModeManager.readSessions(context) }.getOrDefault(emptyList()).filter {
            val day = it.startedAt.take(10)
            day >= iso(start) && day < iso(start + 7 * DAY)
        }
        val habits = runCatching { HabitsRepository(context).overview() }.getOrDefault(emptyList()).map { h ->
            val done = h.lastWeek.count { it == HabitDayStatus.DONE }
            val due = h.lastWeek.count { it == HabitDayStatus.DONE || it == HabitDayStatus.MISSED }
            Triple(h.definition.name, done, due)
        }.filter { it.third > 0 }
        val today = HabitDay.today()
        val late = runCatching { HabitCoach.lateNights(context, today) }.getOrDefault(emptySet())
        val habitPatterns = runCatching { HabitsRepository(context).overview() }.getOrDefault(emptyList()).flatMap { h ->
            runCatching { HabitCoach.forHabit(context, h.definition.id, today, late) }.getOrDefault(emptyList())
                .map { "${h.definition.name}: ${it.replaceFirstChar { c -> c.lowercase() }}" }
        }
        val repo = TasksRepository(context)
        val tasks = (0 until 7).flatMap { offset ->
            val day = iso(start + offset * DAY)
            if (day > TaskDay.today()) emptyList() else runCatching { repo.tasksOn(day) }.getOrDefault(emptyList()).filter { it.isActive }
        }
        val debits = runCatching { MoneyInsights.debits(context, start, end) }.getOrDefault(emptyList())
        return WeekNumbers(
            id = weekId(start),
            title = "Week of ${SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(start))}",
            screenMinutes = screen?.values?.sum(),
            lastWeekScreenMinutes = lastWeek?.values?.sum(),
            topApps = screen.orEmpty().entries.sortedByDescending { it.value }.take(3)
                .map { (labels[it.key] ?: it.key) to it.value },
            deepMinutes = sessions.sumOf { it.totalMinutes },
            deepSessions = sessions.size,
            habits = habits,
            habitPatterns = habitPatterns,
            tasksDone = tasks.count { it.done },
            tasksTotal = tasks.size,
            spent = debits.sumOf { it.amount },
            topCategories = debits.groupBy { it.category }.mapValues { (_, d) -> d.sumOf { it.amount } }
                .entries.sortedByDescending { it.value }.take(3).map { it.key to it.value },
        ).also { cachedTop = screen.orEmpty().entries.sortedByDescending { it.value }.map { it.key } }
    }

    @Volatile private var cachedTop: List<String> = emptyList()

    /** The most used app that has no gentle check yet. */
    private fun tryThis(context: Context, numbers: WeekNumbers): TryThis? {
        val life = Prefs(context).lifeConfig
        val labels = appLabels(context)
        val pkg = cachedTop.firstOrNull { it != context.packageName && it in labels && it !in life.whatForApps && it !in life.purposeCheck }
            ?: return null
        val minutes = numbers.topApps.firstOrNull { it.first == labels[pkg] }?.second ?: 0
        // Long sittings call for a check while in the app; many short opens for a question before.
        val action = if (minutes >= 7 * 60) TryThis.PURPOSE else TryThis.ASK
        return TryThis(action, pkg, labels.getValue(pkg))
    }

    fun markdown(n: WeekNumbers, story: String?, tryThis: TryThis?): String = buildString {
        appendLine("# ${n.title}")
        appendLine()
        story?.let {
            appendLine(it)
            appendLine()
        }
        n.screenMinutes?.let { total ->
            appendLine("## Screen time")
            val change = n.lastWeekScreenMinutes?.takeIf { it > 0 }?.let { last ->
                val diff = total - last
                if (diff >= 0) ", ${BriefLines.minutes(diff)} more than last week" else ", ${BriefLines.minutes(-diff)} less than last week"
            }.orEmpty()
            appendLine("${BriefLines.minutes(total)}$change")
            n.topApps.forEach { (label, minutes) -> appendLine("- $label: ${BriefLines.minutes(minutes)}") }
            appendLine()
        }
        appendLine("## Deep work")
        appendLine(if (n.deepSessions == 0) "No sessions" else "${BriefLines.minutes(n.deepMinutes)} in ${n.deepSessions} ${if (n.deepSessions == 1) "session" else "sessions"}")
        appendLine()
        if (n.habits.isNotEmpty()) {
            appendLine("## Habits")
            n.habits.forEach { (name, done, due) -> appendLine("- $name: $done of $due") }
            n.habitPatterns.forEach { appendLine("- $it") }
            appendLine()
        }
        appendLine("## Tasks")
        appendLine("${n.tasksDone} of ${n.tasksTotal} done")
        appendLine()
        appendLine("## Money")
        appendLine("Spent ${formatAmount(n.spent)}")
        n.topCategories.forEach { (category, total) -> appendLine("- $category: ${formatAmount(total)}") }
        tryThis?.let {
            appendLine()
            appendLine("## Try this")
            appendLine(it.text)
        }
    }

    const val STORY_INSTRUCTIONS =
        "You get one person's week as numbers in markdown. Write two or three short sentences about it for them: " +
            "what stood out and one pattern. Use only the numbers given, plain words, no headings, no lists, no dashes as punctuation."

    private fun screenByApp(context: Context, start: Long, end: Long): Map<String, Int>? {
        if (!PermissionStatus.isUsageStatsGranted(context) || end <= start) return null
        return runCatching {
            val wrapper = EventLogWrapper(context)
            wrapper.aggregateForegroundStats(wrapper.getForegroundStatsByTimestamps(start, end))
                .groupBy { it.applicationId }
                .mapValues { (_, rows) -> (rows.sumOf { it.timeUsed } / 60_000).toInt() }
                .filterValues { it > 0 }
        }.getOrNull()
    }

    private fun appLabels(context: Context): Map<String, String> = runCatching {
        context.getSystemService(android.content.pm.LauncherApps::class.java)
            .getActivityList(null, android.os.Process.myUserHandle())
            .associate { it.applicationInfo.packageName to it.label.toString() }
    }.getOrDefault(emptyMap())

    private fun iso(at: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))

    private fun write(context: Context, name: String, text: String): Uri? {
        val dir = FtwRoot.subDirectory(context, "reports") ?: return null
        val file = dir.findFile(name)?.takeIf { it.isFile } ?: FtwRoot.createFile(dir, "text/markdown", name) ?: return null
        return runCatching {
            context.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(text.toByteArray()) } ?: return null
            file.uri
        }.getOrNull()
    }
}

/** The Sunday evening line that opens the week's review, until Monday ends. */
object WeekLine : KindSource {
    override val kind = HomeLineKind.WEEK
    private const val DAY = 24 * 60 * 60_000L

    override suspend fun items(context: Context, now: Long): List<HomeLineItem> {
        WeekReview.dueWeek(now) ?: return emptyList()
        WeekReview.writeIfDue(context, now) ?: return emptyList()
        val (id, uri) = WeekReview.ready(context) ?: return emptyList()
        val mondayEnd = WeekReview.weekStart(now).let { if (it + DAY > now) it + DAY else it + 8 * DAY }
        return listOf(
            HomeLineItem(
                id = "week:$id",
                kind = kind,
                text = "Your week in review is ready",
                priority = 20,
                expiresAt = mondayEnd,
                tap = HomeLineTap.Report(uri.toString()),
            ),
        )
    }
}
