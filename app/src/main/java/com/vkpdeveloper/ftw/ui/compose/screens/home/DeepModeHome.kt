package com.vkpdeveloper.ftw.ui.compose.screens.home


import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import com.vkpdeveloper.ftw.ui.compose.screens.settings.TimeInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.DeepModeTime
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.cardColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.delay

/** Now, updated only when [DeepModeTime.minutesLeft] changes and only while the screen is in front. */
@Composable
private fun rememberMinuteClock(endsAt: Long, onDue: () -> Unit = {}): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val due by rememberUpdatedState(onDue)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(endsAt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                if (DeepModeTime.isDue(endsAt, now)) {
                    due()
                    break
                }
                delay(DeepModeTime.millisToNextChange(endsAt, now))
            }
        }
    }
    return now
}

/**
 * Home while deep mode is on: the one line, the time left, and a held End.
 * Nothing else, on purpose. [onDue] fires when the end time arrives while
 * home is in front, without waiting for the alarm.
 */
@Composable
fun DeepModeActive(
    goal: String,
    endsAt: Long,
    bottomInset: Dp,
    onDue: () -> Unit,
    onEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val now = rememberMinuteClock(endsAt, onDue)
    val left = DeepModeTime.minutesLeft(endsAt, now)
    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 28.dp)
                .clearAndSetSemantics { contentDescription = "${goal.ifBlank { "Deep mode" }}, $left min left" },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(
                text = goal.ifBlank { "Deep mode" },
                style = FtwTheme.typography.textLarge,
                textAlign = TextAlign.Center,
                maxLines = 4,
            )
            FtwText(
                text = "$left min left",
                style = FtwTheme.typography.textSmall,
                alpha = 0.5f,
                modifier = Modifier.padding(top = 14.dp),
            )
        }
        FtwText(
            text = "Hold to end",
            style = FtwTheme.typography.textSmall,
            alpha = 0.6f,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomInset + 32.dp)
                .homeSurface(paper = FtwTheme.colors.primary.copy(alpha = 0.08f))
                // Before ftwGestures, so its own semantics are cleared and these stand alone.
                .clearAndSetSemantics {
                    contentDescription = "End deep mode"
                    onLongClick(label = "End deep mode") {
                        onEnd()
                        true
                    }
                }
                .ftwGestures(FtwGestures(onLongClick = onEnd))
                .padding(horizontal = 22.dp, vertical = 12.dp),
        )
    }
}

/**
 * Start: what you are doing, then how long, either a length or "Until…" a
 * time on the clock. Deep mode always has a length. [onStart] gets the
 * minutes picked; [onEditApps] opens the blocked apps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeepModeStartSheet(
    goal: String,
    onGoalChange: (String) -> Unit,
    minutes: Int,
    onMinutesChange: (Int) -> Unit,
    onDismiss: () -> Unit,
    onStart: (Int) -> Unit,
    onEditApps: () -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // Ticks on the minute so "Ends at" stays true while the sheet sits open and home is in front.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(DeepModeTime.MINUTE_MS - now % DeepModeTime.MINUTE_MS)
            }
        }
    }
    // "HH:mm" once "Until…" is picked; null while a length is.
    var until by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val chosen = until?.let(DeepModeTime::parseClock)?.let { (hour, minute) -> DeepModeTime.minutesUntil(now, hour, minute) } ?: minutes
    val endsAt = DeepModeManager.clock(context, DeepModeTime.endsAt(now, chosen))
    val style = rowStyle().copy(color = FtwTheme.colors.primary)
    FtwSheet(onDismiss = onDismiss, title = "What are you working on?") {
        BasicTextField(
            value = goal,
            onValueChange = { onGoalChange(it.replace('\n', ' ').take(MAX_GOAL_LENGTH)) },
            textStyle = style,
            singleLine = true,
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            modifier = Modifier
                .fillMaxWidth()
                .homeSurface(RoundedCornerShape(16.dp), 16.dp, paper = cardColor())
                .padding(16.dp)
                .focusRequester(focus),
            decorationBox = { inner ->
                Box {
                    if (goal.isEmpty()) FtwText(text = "Finish the pricing page", style = style, color = dimColor())
                    inner()
                }
            },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DeepModeTime.LENGTHS.forEach { length ->
                FtwChip(text = "$length min", selected = until == null && length == minutes, onClick = {
                    until = null
                    picking = false
                    onMinutesChange(length)
                })
            }
            FtwChip(
                text = if (until == null) "Until…" else "Until $endsAt",
                selected = until != null,
                onClick = {
                    if (until == null) until = untilStart(now)
                    picking = !picking
                },
            )
        }
        val untilTime = until
        if (picking && untilTime != null) {
            Box(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                TimeInput(untilTime) { typed -> until = typed }
            }
        }
        FtwText(
            text = "Ends at $endsAt",
            style = rowStyle(),
            color = dimColor(),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        BlockedAppsLine(onEditApps)
        // The goal is optional: a session without one shows as "Deep mode".
        SolidButton(
            text = "Start",
            onClick = { onStart(chosen) },
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** "Until…" starts an hour from now, on a five-minute mark. */
private fun untilStart(now: Long): String {
    val calendar = java.util.Calendar.getInstance().apply { timeInMillis = now + 60 * DeepModeTime.MINUTE_MS }
    val minute = (calendar.get(java.util.Calendar.MINUTE) + 4) / 5 * 5
    calendar.set(java.util.Calendar.MINUTE, 0)
    calendar.add(java.util.Calendar.MINUTE, minute)
    return "%02d:%02d".format(
        java.util.Locale.US,
        calendar.get(java.util.Calendar.HOUR_OF_DAY),
        calendar.get(java.util.Calendar.MINUTE),
    )
}

/** "Blocks 12 apps · Edit": what deep mode will block, counting only apps on this phone. */
@Composable
private fun BlockedAppsLine(onEditApps: () -> Unit) {
    val context = LocalContext.current
    val installed by produceState<Int?>(null) {
        value = withContext(Dispatchers.Default) {
            DeepModeManager.installedBlockedCount(context)
        }
    }
    val text = when (val count = installed) {
        null -> "Blocked apps · Edit"
        0 -> "Blocks none of your apps · Edit"
        1 -> "Blocks 1 app · Edit"
        else -> "Blocks $count apps · Edit"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "Edit blocked apps", role = Role.Button, onClick = onEditApps),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(text = text, style = rowStyle(), color = dimColor(), textAlign = TextAlign.Center)
    }
}

/**
 * Ending, early or once time is up: the goal already says what the session
 * was for, so the note is optional. The note lives with the caller, so
 * closing the sheet never loses it.
 */
@Composable
fun DeepModeEndSheet(
    title: String,
    goal: String,
    note: String,
    onNoteChange: (String) -> Unit,
    ghost: String,
    solid: String,
    onGhost: () -> Unit,
    onSolid: () -> Unit,
    onDismiss: () -> Unit,
) {
    val style = rowStyle().copy(color = FtwTheme.colors.primary)
    FtwSheet(onDismiss = onDismiss, title = title) {
        if (goal.isNotBlank()) SheetText(goal)
        BasicTextField(
            value = note,
            onValueChange = { onNoteChange(it.take(MAX_NOTE_LENGTH)) },
            textStyle = style,
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .heightIn(min = 72.dp)
                .homeSurface(RoundedCornerShape(16.dp), 16.dp, paper = cardColor())
                .padding(16.dp),
            decorationBox = { inner ->
                Box {
                    if (note.isEmpty()) FtwText(text = "Add a note", style = style, color = dimColor())
                    inner()
                }
            },
        )
        PopupButtons(ghost = ghost, solid = solid, onGhost = onGhost, onSolid = onSolid)
    }
}

private const val MAX_GOAL_LENGTH = 120
private const val MAX_NOTE_LENGTH = 200
