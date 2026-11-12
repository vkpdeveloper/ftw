package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi.Role
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi.ToolStatus
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/** One row of the conversation: a message, or the thinking and tool steps that led to one. */
internal sealed interface ChatRow {
    val key: String

    @Immutable
    data class Message(val message: ChatGptMessageUi) : ChatRow {
        override val key get() = message.id
    }

    /**
     * Thoughts and tool calls between two messages. [startedAt] and [endedAt]
     * give "Thought for 6s"; 0 means the time is unknown (older saved chats).
     * A live block with no steps yet is the "Thinking" placeholder.
     */
    @Immutable
    data class Work(
        override val key: String,
        val steps: List<ChatGptMessageUi>,
        val startedAt: Long,
        val endedAt: Long,
        val live: Boolean,
    ) : ChatRow
}

internal fun chatRows(state: ChatGptUiState): List<ChatRow> {
    val rows = mutableListOf<ChatRow>()
    var pending = mutableListOf<ChatGptMessageUi>()
    var before: ChatGptMessageUi? = null
    val turnOpen = state.isResponding || state.pendingApproval != null

    fun flush(next: ChatGptMessageUi?) {
        if (pending.isEmpty()) return
        val previous = before
        rows += ChatRow.Work(
            // Keyed by the message it follows, so the "Thinking" placeholder and
            // the block that replaces it are the same item.
            key = "work:${previous?.id ?: pending.first().id}",
            steps = pending,
            startedAt = if (previous?.role == Role.USER) previous.createdAt else pending.first().createdAt,
            endedAt = next?.createdAt ?: pending.last().createdAt,
            live = next == null && turnOpen,
        )
        pending = mutableListOf()
    }

    for (message in state.messages) {
        // An offer to remember shows as its own line under the answer, not as a step.
        if (message.role == Role.TOOL && message.toolName == "suggest_memory") continue
        if (message.role == Role.THOUGHT || message.role == Role.TOOL) {
            pending += message
            continue
        }
        flush(message)
        rows += ChatRow.Message(message)
        before = message
    }
    val last = before
    if (pending.isNotEmpty()) {
        flush(null)
    } else if (state.isResponding && last?.role == Role.USER) {
        rows += ChatRow.Work("work:${last.id}", emptyList(), last.createdAt, 0, live = true)
    }
    return rows
}

private enum class StepState { ACTIVE, DONE, FAILED }

private data class Step(
    val key: String,
    @DrawableRes val icon: Int,
    val label: String,
    val detail: String?,
    val state: StepState,
)

private fun ChatRow.Work.toSteps(): List<Step> = steps.flatMapIndexed { index, message ->
    val isLast = index == steps.lastIndex
    when (message.role) {
        Role.THOUGHT -> {
            val parts = thoughtStepTexts(message.text)
            parts.mapIndexed { part, text ->
                Step(
                    key = "${message.id}:$part",
                    icon = R.drawable.ic_hi_brain,
                    label = text.label,
                    detail = text.detail,
                    state = if (live && isLast && part == parts.lastIndex) StepState.ACTIVE else StepState.DONE,
                )
            }
        }
        else -> listOf(toolStep(message))
    }
}

private fun toolStep(message: ChatGptMessageUi): Step {
    val text = toolStepText(message)
    val (icon, state) = when (message.toolStatus) {
        ToolStatus.RUNNING, null -> R.drawable.ic_hi_wrench to StepState.ACTIVE
        ToolStatus.COMPLETE, ToolStatus.APPROVED -> R.drawable.ic_hi_check_circle to StepState.DONE
        ToolStatus.FAILED, ToolStatus.DENIED, ToolStatus.STOPPED -> R.drawable.ic_hi_cancel_circle to StepState.FAILED
    }
    return Step(message.id, icon, text.label, text.detail, state)
}

/** A step's words, shared by this chat and the computer's view of it (LinkChats). */
internal data class StepText(val label: String, val detail: String?)

internal fun toolStepText(message: ChatGptMessageUi): StepText {
    val (running, done) = message.toolLabel?.let { it to it } ?: toolLabels(message.toolName)
    return when (message.toolStatus) {
        ToolStatus.RUNNING, null -> StepText(running, null)
        ToolStatus.COMPLETE, ToolStatus.APPROVED -> StepText(done, null)
        ToolStatus.FAILED -> StepText(running, "Didn't work")
        ToolStatus.DENIED -> StepText(running, "You said no")
        ToolStatus.STOPPED -> StepText(running, "Stopped")
    }
}

/** One step per "**Title** body" part of a reasoning summary. */
internal fun thoughtStepTexts(text: String): List<StepText> =
    thoughtParts(text).map { (title, body) -> StepText(title ?: body.orEmpty(), if (title != null) body else null) }

/**
 * Reasoning summaries arrive as "**Title** body" parts. Each part becomes a
 * step; text before the first title (rare) is a step of its own.
 */
private fun thoughtParts(text: String): List<Pair<String?, String?>> {
    val titles = TITLE.findAll(text).toList()
    if (titles.isEmpty()) return listOfNotNull(text.clean()?.let { null to it })
    val parts = mutableListOf<Pair<String?, String?>>()
    text.substring(0, titles.first().range.first).clean()?.let { parts += null to it }
    titles.forEachIndexed { index, match ->
        val end = titles.getOrNull(index + 1)?.range?.first ?: text.length
        parts += match.groupValues[1].trim() to text.substring(match.range.last + 1, end).clean()
    }
    return parts
}

private fun String.clean(): String? = replace("**", "").trim().ifEmpty { null }

private val TITLE = Regex("""\*\*([^*\n]+)\*\*""")

@Composable
internal fun WorkBlock(work: ChatRow.Work) {
    // The 1 s "Thinking · 6s" tick recomposes this; the thought parsing need not rerun.
    val steps = remember(work) { work.toSteps() }
    var open by rememberSaveable(work.key) { mutableStateOf(work.live) }
    var touched by rememberSaveable(work.key) { mutableStateOf(false) }
    // Open while it works, fold away a beat after the answer starts, unless
    // the user has opened or closed it themselves.
    LaunchedEffect(work.live) {
        if (work.live) {
            open = true
        } else if (!touched) {
            delay(AUTO_CLOSE_MS)
            open = false
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(work.live) {
        while (work.live) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val chevron by animateFloatAsState(if (open) 180f else 0f, tween(220), label = "chevron")
    val dim = FtwTheme.colors.primary.copy(alpha = 0.55f)

    // Glass: the steps sit on a compact glass card; the answer stays plain text.
    val card = if (isGlass) {
        Modifier.fillMaxWidth().glass(cornerRadius = 22.dp, blur = 16.dp).padding(horizontal = 14.dp, vertical = 8.dp)
    } else {
        Modifier.fillMaxWidth().padding(horizontal = 4.dp)
    }
    Column(modifier = card) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(
                    enabled = steps.isNotEmpty(),
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    touched = true
                    open = !open
                }
                .padding(vertical = 4.dp),
        ) {
            Icon(painterResource(R.drawable.ic_hi_brain), null, tint = dim, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            AnimatedContent(
                targetState = work.live,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                label = "workHeader",
            ) { live ->
                FtwText(text = headerLabel(work, live, now), style = FtwTheme.typography.textSmall, color = dim)
            }
            if (steps.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    painterResource(R.drawable.ic_hi_chevron_down),
                    contentDescription = if (open) "Hide steps" else "Show steps",
                    tint = dim,
                    modifier = Modifier.size(16.dp).rotate(chevron),
                )
            }
        }
        AnimatedVisibility(
            visible = open && steps.isNotEmpty(),
            enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
            exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)),
        ) {
            Column(modifier = Modifier.padding(top = 10.dp)) {
                steps.forEachIndexed { index, step ->
                    // Steps that arrive while it works grow in; reopening an old
                    // block shows them at once.
                    val appear = remember(step.key) { MutableTransitionState(!work.live).apply { targetState = true } }
                    AnimatedVisibility(
                        visibleState = appear,
                        enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                    ) {
                        StepRow(step, isLast = index == steps.lastIndex)
                    }
                }
            }
        }
    }
}

private fun headerLabel(work: ChatRow.Work, live: Boolean, now: Long): String {
    if (live) {
        val seconds = ((now - work.startedAt) / 1_000).toInt()
        return if (work.startedAt > 0 && seconds >= ELAPSED_VISIBLE_AFTER_SECONDS) "Thinking · ${seconds}s" else "Thinking"
    }
    if (work.startedAt <= 0 || work.endedAt <= 0) return "Thought for a few seconds"
    // Time an approval card sat waiting on the user is not thinking.
    val waited = work.steps.sumOf { it.approvalWaitMs }
    val seconds = ((work.endedAt - work.startedAt - waited) / 1_000).coerceAtLeast(1)
    return "Thought for ${seconds}s"
}

@Composable
private fun StepRow(step: Step, isLast: Boolean) {
    val primary = FtwTheme.colors.primary
    val labelAlpha = when (step.state) {
        StepState.ACTIVE -> 0.9f
        StepState.DONE -> 0.7f
        StepState.FAILED -> 0.55f
    }
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(16.dp).fillMaxHeight(),
        ) {
            Crossfade(targetState = step.icon, animationSpec = tween(200), label = "stepIcon") { icon ->
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    tint = primary.copy(alpha = if (step.state == StepState.ACTIVE) 0.85f else 0.5f),
                    modifier = Modifier.padding(top = 2.dp).size(16.dp),
                )
            }
            if (!isLast) {
                Spacer(
                    Modifier
                        .padding(vertical = 4.dp)
                        .width(1.dp)
                        .weight(1f)
                        .background(primary.copy(alpha = 0.15f)),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f).padding(bottom = if (isLast) 0.dp else 14.dp)) {
            FtwText(text = step.label, style = FtwTheme.typography.textSmall, color = primary.copy(alpha = labelAlpha))
            step.detail?.let {
                Spacer(Modifier.height(2.dp))
                FtwText(
                    text = it,
                    style = FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.9f),
                    color = primary.copy(alpha = 0.45f),
                )
            }
        }
    }
}

/** Fades and lifts a row in once, the first time it is shown. Rows that are not new get nothing. */
internal fun Modifier.riseIn(enabled: Boolean): Modifier = if (!enabled) this else composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(320, easing = FastOutSlowInEasing)) }
    val lift = with(LocalDensity.current) { 12.dp.toPx() }
    graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * lift
    }
}

/** What a tool call reads as while it runs, and once it's done. */
private fun toolLabels(name: String?): Pair<String, String> = when (name) {
    "web_search" -> "Searching the web" to "Searched the web"
    "get_spend_summary" -> "Reading spend summary" to "Read spend summary"
    "list_transactions" -> "Reading transactions" to "Read transactions"
    "get_budget_overview" -> "Reading budget" to "Read budget"
    "list_subscriptions" -> "Reading subscriptions" to "Read subscriptions"
    "get_spend_breakdown" -> "Breaking down spend" to "Broke down spend"
    "get_monthly_report" -> "Building the monthly report" to "Built the monthly report"
    "manage_subscription" -> "Updating subscriptions" to "Updated subscriptions"
    "list_log_kinds", "read_logs" -> "Reading logs" to "Read logs"
    "parse_quick_log" -> "Reading a log entry" to "Read a log entry"
    "list_habits", "get_habit_history" -> "Reading habits" to "Read habits"
    "mark_habit" -> "Updating a habit" to "Updated a habit"
    "get_screen_time" -> "Reading screen time" to "Read screen time"
    "get_app_usage_patterns" -> "Reading app usage" to "Read app usage"
    "list_installed_apps" -> "Reading installed apps" to "Read installed apps"
    "run_system_command" -> "Running a system command" to "Ran a system command"
    "set_deep_mode" -> "Changing deep mode" to "Changed deep mode"
    "get_deep_work_history" -> "Reading deep work sessions" to "Read deep work sessions"
    "get_device_glance" -> "Checking the phone" to "Checked the phone"
    "get_steps" -> "Reading steps" to "Read steps"
    "recall_memories" -> "Checking memory" to "Checked memory"
    "remember_memory" -> "Saving to memory" to "Saved to memory"
    "forget_memory" -> "Forgetting something" to "Forgot something"
    "list_tasks" -> "Reading tasks" to "Read tasks"
    "add_tasks" -> "Adding tasks" to "Added tasks"
    "update_task" -> "Updating a task" to "Updated a task"
    "append_log" -> "Writing a log" to "Wrote a log"
    null -> "Looking something up" to "Looked something up"
    else -> name.replace('_', ' ').replaceFirstChar(Char::uppercase).let { "$it…" to it }
}

private const val AUTO_CLOSE_MS = 1_000L
private const val ELAPSED_VISIBLE_AFTER_SECONDS = 3
