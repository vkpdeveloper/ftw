package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.AiBlockedException
import com.vkpdeveloper.ftw.tasks.StepDay
import com.vkpdeveloper.ftw.tasks.TaskCoach
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.screens.settings.PillButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Calendar

private enum class StuckStep { MENU, SMALLER, DAY }

/**
 * Stuck task nudge (N88): opened from a task's "Moved 3 times" line. Make it
 * smaller (AI suggests a first step), pick a day, or drop it.
 */
@Composable
fun StuckTaskSheet(
    task: TaskItem,
    moved: Int,
    canAskAi: Boolean,
    onUse: (String) -> Unit,
    onPickDay: (String) -> Unit,
    onDrop: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var step by remember { mutableStateOf(StuckStep.MENU) }
    var proposal by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(step) {
        if (step != StuckStep.SMALLER || proposal != null) return@LaunchedEffect
        runCatching { TaskCoach.smaller(context, task.text) }
            .onSuccess { if (it == null) failed = NO_ANSWER else proposal = it }
            .onFailure { failed = failure(it) }
    }
    FtwSheet(onDismiss = onDismiss, title = "\"${task.text}\" has moved $moved days") {
        when (step) {
            StuckStep.MENU -> {
                if (canAskAi) SheetAction("Make it smaller", onClick = { step = StuckStep.SMALLER })
                SheetAction("Pick a day", onClick = { step = StuckStep.DAY })
                SheetAction("Drop", onClick = onDrop)
            }
            StuckStep.SMALLER -> {
                val text = proposal
                when {
                    failed != null -> SheetText(failed.orEmpty())
                    text == null -> SheetText("Thinking of a first step...")
                    else -> {
                        SheetText(text)
                        PopupButtons(ghost = "Not now", solid = "Use this", onGhost = onDismiss, onSolid = { onUse(text) })
                    }
                }
            }
            StuckStep.DAY -> dayChoices().forEach { (label, date) -> SheetAction(label, onClick = { onPickDay(date) }) }
        }
    }
}

private class Step(val text: String, checked: Boolean, day: StepDay) {
    var checked by mutableStateOf(checked)
    var day by mutableStateOf(day)
}

/**
 * Break it down (N89): AI splits a big task into steps; each row has a check
 * and a day (Today, Tomorrow, Later), filled so no day goes over its limit.
 */
@Composable
fun BreakDownSheet(task: TaskItem, repo: TasksRepository, scope: CoroutineScope, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val steps = remember { mutableStateListOf<Step>() }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(task.id) {
        runCatching {
            val lines = TaskCoach.breakDown(context, task.text)
            val today = TaskDay.today()
            val max = TasksRepository.MAX_TASKS_PER_DAY
            val days = TaskCoach.defaultDays(
                lines.size,
                roomToday = max - repo.tasksOn(today).size,
                roomTomorrow = max - repo.tasksOn(TaskDay.addDays(today, 1)).size,
            )
            lines.zip(days) { line, day -> Step(line, true, day) }
        }.onSuccess { if (it.isEmpty()) failed = NO_ANSWER else steps.addAll(it) }
            .onFailure { failed = failure(it) }
    }
    FtwSheet(onDismiss = onDismiss, title = task.text) {
        when {
            failed != null -> SheetText(failed.orEmpty())
            steps.isEmpty() -> SheetText("Breaking it down...")
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    steps.forEach { step -> StepRow(step) }
                }
                val count = steps.count { it.checked }
                SolidButton(
                    text = if (count == 1) "Add 1 task" else "Add $count tasks",
                    modifier = Modifier.padding(top = 14.dp),
                    enabled = count > 0,
                ) {
                    val chosen = steps.filter { it.checked }.map { it.text to it.day }
                    // The home screen's scope: Undo outlives this sheet.
                    scope.launch { addSteps(context, repo, chosen, scope) }
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun StepRow(step: Step) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Checkbox) { step.checked = !step.checked }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = if (step.checked) "✓" else "○",
            style = FtwTheme.typography.textSmall,
            modifier = Modifier.width(26.dp),
        )
        FtwText(
            text = step.text,
            style = FtwTheme.typography.textSmall,
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { alpha = if (step.checked) 1f else 0.45f },
        )
        PillButton(step.day.label, modifier = Modifier.padding(start = 8.dp)) {
            step.day = StepDay.entries[(step.day.ordinal + 1) % StepDay.entries.size]
        }
    }
}

/** Adds [steps] on their days; Later is the first day after tomorrow with room. Undo takes them all off. */
private suspend fun addSteps(
    context: Context,
    repo: TasksRepository,
    steps: List<Pair<String, StepDay>>,
    scope: CoroutineScope,
) {
    val today = TaskDay.today()
    val later = (2..30).map { TaskDay.addDays(today, it) }
        .firstOrNull { repo.tasksOn(it).size < TasksRepository.MAX_TASKS_PER_DAY }
        ?: TaskDay.addDays(today, 2)
    val added = steps.groupBy({ it.second }, { it.first }).flatMap { (day, texts) ->
        val date = when (day) {
            StepDay.TODAY -> today
            StepDay.TOMORROW -> TaskDay.addDays(today, 1)
            StepDay.LATER -> later
        }
        runCatching { repo.addAll(texts, date) }.getOrDefault(emptyList()).map { it to date }
    }
    val skipped = steps.size - added.size
    val text = buildString {
        append(if (added.size == 1) "Added 1 task" else "Added ${added.size} tasks")
        if (skipped > 0) append(", $skipped didn't fit")
    }
    FtwToast.show(context, ToastMessage(text, action = "Undo", onAction = {
        scope.launch { added.forEach { (task, date) -> runCatching { repo.delete(task.id, date) } } }
    }))
}

/** Tomorrow, then the coming Saturday and Monday when those are later still. */
private fun dayChoices(): List<Pair<String, String>> {
    val today = TaskDay.today()
    val tomorrow = TaskDay.addDays(today, 1)
    // The task day turns at 4 AM, so read the weekday off its date, not the clock.
    val weekday = Calendar.getInstance().apply {
        time = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(today) ?: return@apply
    }.get(Calendar.DAY_OF_WEEK)
    fun next(target: Int) = TaskDay.addDays(today, ((target - weekday + 7) % 7).let { if (it == 0) 7 else it })
    return listOf("Tomorrow" to tomorrow, "Saturday" to next(Calendar.SATURDAY), "Monday" to next(Calendar.MONDAY))
        .distinctBy { it.second }
        .filter { it.first == "Tomorrow" || it.second != tomorrow }
}

private const val NO_ANSWER = "No answer came back. Try again in a bit."

private fun failure(error: Throwable): String =
    (error as? AiBlockedException)?.block?.message ?: "Couldn't reach AI. Try again in a bit."
