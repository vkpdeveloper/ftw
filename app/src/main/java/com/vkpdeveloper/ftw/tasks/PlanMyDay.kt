package com.vkpdeveloper.ftw.tasks

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.briefs.LifeAi
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.homeline.CalEvent
import com.vkpdeveloper.ftw.homeline.CalendarReader
import com.vkpdeveloper.ftw.homeline.EventRules
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One row of a planned day: a task or an event at [minute] past midnight. */
data class PlanSlot(val minute: Int, val text: String, val event: Boolean = false, val taskId: String? = null)

data class DayPlan(val slots: List<PlanSlot>, val wontFit: Int) {
    /** Task ids in planned order, for Use this order. */
    val order: List<String> get() = slots.mapNotNull { it.taskId }
}

/**
 * N54: today's open tasks laid around today's events. Timed tasks keep their
 * time; the rest fill free time in [BLOCK_MIN] blocks from now (or the usual
 * deep-work hour, if that's later), until [DAY_END]. The model may only
 * reorder the untimed tasks; the times are always worked out here.
 */
object DayPlanner {
    const val BLOCK_MIN = 45
    const val DAY_END = 21 * 60
    /** Planned after midnight but before [NIGHT_END], the day starts at [DAY_START]. */
    const val NIGHT_END = 5 * 60
    const val DAY_START = 8 * 60

    fun build(open: List<TaskItem>, events: List<CalEvent>, nowMinute: Int, focusMinute: Int?): DayPlan {
        val busy = events.map { minuteOf(it.begin) to minuteOf(it.end).let { end -> if (end <= minuteOf(it.begin)) DAY_END else end } }
        val slots = mutableListOf<PlanSlot>()
        events.forEach { slots += PlanSlot(minuteOf(it.begin), it.title, event = true) }
        open.filter { it.time != null }.forEach { task ->
            slots += PlanSlot(minutes(task.time!!), task.text, taskId = task.id)
        }
        val from = if (nowMinute < NIGHT_END) DAY_START else roundUp(nowMinute)
        var cursor = maxOf(from, focusMinute?.takeIf { it > from } ?: 0)
        var wontFit = 0
        open.filter { it.time == null }.forEach { task ->
            var start = cursor
            while (true) {
                val clash = busy.firstOrNull { (from, to) -> start < to && start + BLOCK_MIN > from }
                    ?: slots.firstOrNull { !it.event && it.taskId != null && it.minute in start until start + BLOCK_MIN }
                        ?.let { it.minute to it.minute + BLOCK_MIN }
                if (clash == null) break
                start = roundUp(clash.second)
            }
            if (start + BLOCK_MIN > DAY_END) {
                wontFit++
            } else {
                slots += PlanSlot(start, task.text, taskId = task.id)
                cursor = start + BLOCK_MIN
            }
        }
        return DayPlan(slots.sortedBy { it.minute }, wontFit)
    }

    /** The model's order ("3, 1, 2"), only when it names every untimed task exactly once. */
    fun reorder(untimed: List<TaskItem>, answer: String?): List<TaskItem> {
        val numbers = Regex("""\d+""").findAll(answer.orEmpty()).map { it.value.toInt() }.toList()
        if (numbers.size != untimed.size || numbers.toSet() != (1..untimed.size).toSet()) return untimed
        return numbers.map { untimed[it - 1] }
    }

    /** The hour deep mode usually starts, from past sessions, rounded to the half hour. */
    fun usualFocusMinute(starts: List<Int>): Int? {
        if (starts.size < 3) return null
        return starts.groupingBy { it / 30 * 30 }.eachCount().maxByOrNull { it.value }?.key
    }

    fun minutes(time: String): Int = time.substringBefore(':').toInt() * 60 + time.substringAfter(':').toInt()
    private fun roundUp(minute: Int) = (minute + 14) / 15 * 15
    private fun minuteOf(at: Long) = Calendar.getInstance().run {
        timeInMillis = at
        get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE)
    }
}

object PlanMyDay {
    private const val INSTRUCTIONS =
        "Order these tasks for today: what is time-sensitive or matters most first. Reply with the numbers only, comma separated."

    suspend fun plan(context: Context, now: Long = System.currentTimeMillis()): DayPlan = withContext(Dispatchers.IO) {
        val open = TasksRepository(context).todayTasks().filter { !it.done }.sortedBy { it.order }
        val events = CalendarReader.today(context, now)
        val starts = runCatching { DeepModeManager.readSessions(context) }.getOrDefault(emptyList()).mapNotNull {
            Regex("""T(\d{2}):(\d{2})""").find(it.startedAt)?.destructured?.let { (h, m) -> h.toInt() * 60 + m.toInt() }
        }
        val untimed = open.filter { it.time == null }
        val ordered = if (untimed.size >= 2 && AiGate.allows(context, AiScope.TASKS)) {
            val answer = LifeAi.text(
                context,
                "plan",
                INSTRUCTIONS,
                untimed.mapIndexed { i, t -> "${i + 1}. ${t.text}" }.joinToString("\n"),
                AiSurface.TASKS,
                AiTier.QUICK,
                timeoutMs = 15_000L,
            )
            DayPlanner.reorder(untimed, answer)
        } else untimed
        val nowMinute = Calendar.getInstance().run {
            timeInMillis = now
            get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE)
        }
        DayPlanner.build(open.filter { it.time != null } + ordered, events, nowMinute, DayPlanner.usualFocusMinute(starts))
    }

    /** Puts today's tasks in the planned order; tasks not in the plan keep their place after it. */
    suspend fun apply(context: Context, plan: DayPlan) {
        val repo = TasksRepository(context)
        val tasks = repo.todayTasks()
        val byId = tasks.associateBy { it.id }
        val planned = plan.order.mapNotNull(byId::get)
        repo.replaceAll((planned + tasks.filter { it.id !in plan.order }).map { it.text })
    }
}

/** The plan as plain rows: time and what. Use this order reorders today's tasks to match. */
@Composable
fun PlanMyDaySheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val plan by produceState<DayPlan?>(null) { value = runCatching { PlanMyDay.plan(context) }.getOrNull() ?: DayPlan(emptyList(), 0) }
    FtwSheet(onDismiss = onDismiss, title = "Today") {
        val current = plan
        when {
            current == null -> SheetText("Planning...")
            current.slots.isEmpty() -> SheetText("Nothing to plan. Add a task first.")
            else -> {
                current.slots.forEach { slot ->
                    val clock = EventRules.clock(Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, slot.minute / 60)
                        set(Calendar.MINUTE, slot.minute % 60)
                    }.timeInMillis)
                    SheetText("$clock  ${slot.text}${if (slot.event) " (event)" else ""}")
                }
                if (current.wontFit > 0) {
                    SheetText("${current.wontFit} won't fit before 9 pm.")
                }
                SheetAction("Use this order", onClick = {
                    scope.launch {
                        runCatching { PlanMyDay.apply(context, current) }
                        onDismiss()
                    }
                })
            }
        }
    }
}
