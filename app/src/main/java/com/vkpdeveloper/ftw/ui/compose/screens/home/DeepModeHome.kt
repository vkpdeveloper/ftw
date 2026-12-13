package com.vkpdeveloper.ftw.ui.compose.screens.home


import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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

/** Start: what you are doing, then how long. Deep mode always has a length. */
@Composable
fun DeepModeStartSheet(
    goal: String,
    onGoalChange: (String) -> Unit,
    minutes: Int,
    onMinutesChange: (Int) -> Unit,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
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
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            DeepModeTime.LENGTHS.forEach { length ->
                FtwChip(text = "$length min", selected = length == minutes, onClick = { onMinutesChange(length) })
            }
        }
        FtwText(
            text = "Ends at ${DeepModeManager.clock(context, DeepModeTime.endsAt(now, minutes))}",
            style = rowStyle(),
            color = dimColor(),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        // The goal is optional: a session without one shows as "Deep mode".
        SolidButton(
            text = "Start",
            onClick = onStart,
            modifier = Modifier.padding(top = 12.dp),
        )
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
