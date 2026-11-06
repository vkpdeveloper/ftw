package com.vkpdeveloper.ftw.tasks

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONArray

/** Which day a broken-down step lands on. */
enum class StepDay(val label: String) { TODAY("Today"), TOMORROW("Tomorrow"), LATER("Later") }

/**
 * Stuck task nudge (N88) and Break it down (N89). How often a task moved is
 * plain date math on `rolledFrom`; AI only words the smaller step and the
 * breakdown, through [QuickAi] (so the AI switch, limit and usage apply).
 */
object TaskCoach {
    /** A task that rolled over this many days gets the nudge. */
    const val STUCK_AFTER = 3

    /** Days the task has been carried forward: one rollover per day. */
    fun timesMoved(task: TaskItem, today: String): Int =
        task.rolledFrom?.let { TaskDay.daysBetween(it, today) }?.coerceAtLeast(0) ?: 0

    fun isStuck(task: TaskItem, today: String): Boolean = !task.done && timesMoved(task, today) >= STUCK_AFTER

    /** Fill today's room first, then tomorrow's, then later. */
    fun defaultDays(count: Int, roomToday: Int, roomTomorrow: Int): List<StepDay> = List(count) { index ->
        when {
            index < roomToday -> StepDay.TODAY
            index < roomToday + roomTomorrow -> StepDay.TOMORROW
            else -> StepDay.LATER
        }
    }

    /** Two to five steps, each a short task line. */
    suspend fun breakDown(context: Context, task: String): List<String> =
        parseSteps(ask(context, BREAK_DOWN, task)).take(MAX_STEPS)

    /** One smaller first step for a task that keeps moving, or null. */
    suspend fun smaller(context: Context, task: String): String? =
        clean(ask(context, SMALLER, task)).takeIf { it.isNotBlank() }

    /** A JSON array of strings, or failing that one step per line. */
    internal fun parseSteps(answer: String): List<String> {
        val body = answer.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val fromJson = runCatching {
            val array = JSONArray(body.substring(body.indexOf('['), body.lastIndexOf(']') + 1))
            List(array.length()) { array.optString(it) }
        }.getOrNull()
        return (fromJson ?: body.lines()).map(::clean).filter { it.isNotBlank() }.distinct()
    }

    private fun clean(line: String): String = line.trim()
        .replace(Regex("""^([-*•]|\d+[.)])\s*"""), "")
        .trim('"', ' ', '.')
        .take(TaskItem.MAX_TEXT_LENGTH)

    private suspend fun ask(context: Context, instructions: String, task: String): String {
        val text = StringBuilder()
        QuickAi(context, AiSurface.TASKS)
            .ask(instructions, listOf(CodexInputItem.Message("user", task)), cacheKey = "ftw-quick-tasks")
            .collect { if (it is QuickEvent.Text) text.append(it.delta) }
        return text.toString()
    }

    private const val MAX_STEPS = 5

    private const val RULES =
        "Each step is a task line under 10 words that starts with a verb and can be done without more context. " +
            "Keep names and places from the task. No dates, numbering or commentary."

    private const val BREAK_DOWN =
        "Break this task into 2 to 5 steps, in the order they'd be done. $RULES Reply with only a JSON array of strings."

    private const val SMALLER =
        "This task keeps getting moved to the next day. Suggest one smaller first step that takes under 30 minutes. " +
            "$RULES Reply with only the step."
}
