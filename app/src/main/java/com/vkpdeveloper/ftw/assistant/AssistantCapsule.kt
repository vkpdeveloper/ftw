@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.vkpdeveloper.ftw.assistant

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface
import kotlinx.coroutines.launch

/** Height of the microphone circle and the one-line text pill beside it. */
private val CAPSULE_HEIGHT = 48.dp

internal const val TYPE_PROMPT = "Type a command"

/** A chip under the capsule: a way forward the round button doesn't already offer. */
internal data class CapsuleAction(val label: String, val run: () -> Unit)

/**
 * The assistant over other apps, drawn like the home dock: a round button
 * beside a pill, both on the sheet surface so they read over any app.
 * In typing mode the pill is the text field and the button sends. A reply
 * grows the pill to fit; choices sit below in one card.
 */
@Composable
internal fun AssistantCapsule(
    text: String,
    action: String,
    onLeft: Boolean,
    listening: Boolean,
    /** The mic button's scale while listening, read at draw time. */
    level: () -> Float,
    typing: Boolean,
    typed: String,
    /** A reply or status, read out by TalkBack. Partial words are not. */
    announce: Boolean,
    /** A reply is showing, so the pill may grow past two lines. */
    tall: Boolean,
    choices: List<AssistantChoice>,
    plan: List<PlanStep>,
    done: List<PlanDone>,
    onRunPlan: (Set<Int>) -> Unit,
    onUndoStep: (Long) -> Unit,
    actions: List<CapsuleAction>,
    onAction: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onTyped: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
    onTouch: () -> Unit,
    onHeight: (Int) -> Unit,
) {
    val inputFocus = remember { FocusRequester() }
    val microphoneFirst = onLeft != (LocalLayoutDirection.current == LayoutDirection.Rtl)
    LaunchedEffect(typing) { if (typing) inputFocus.requestFocus() }
    val bobble = remember { Animatable(.94f) }
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { reveal.animateTo(1f, tween(180)) }
        bobble.animateTo(1.02f, tween(100))
        bobble.animateTo(1f, tween(120))
    }
    val configuration = LocalConfiguration.current
    val maxWidth = (configuration.screenWidthDp.dp - 32.dp).coerceIn(100.dp, 360.dp)
    // Full width while an answer streams in, so the window doesn't resize on every word.
    val expanded = typing || tall || action == "Cancel" || choices.isNotEmpty() || actions.isNotEmpty() || plan.isNotEmpty() || done.isNotEmpty()
    val base = rowStyle()
    val style = base.copy(lineHeight = base.fontSize * 1.4f)
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    // Centres one line in the pill; a very large font size just gets a smaller margin.
    val textInset = ((CAPSULE_HEIGHT - lineHeight) / 2).coerceAtLeast(8.dp)
    // Status lines stay short; an answer may take six lines or 40% of the screen.
    val textMax =
        if (tall) minOf(lineHeight * 6, configuration.screenHeightDp.dp * 0.4f) else lineHeight * 2
    val textScroll = rememberScrollState()
    LaunchedEffect(text) { textScroll.scrollTo(0) }
    val pill = RoundedCornerShape(CAPSULE_HEIGHT / 2)
    Column(
        Modifier.widthIn(min = 100.dp, max = maxWidth)
            .then(if (expanded) Modifier.width(maxWidth) else Modifier.width(IntrinsicSize.Max))
            .onSizeChanged { onHeight(it.height) }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        onTouch()
                    }
                }
            }
            .graphicsLayer {
                scaleX = bobble.value
                scaleY = bobble.value
                transformOrigin = TransformOrigin(if (onLeft) 0f else 1f, .5f)
            }
            .drawWithContent {
                val shown = CAPSULE_HEIGHT.toPx() + (size.width - CAPSULE_HEIGHT.toPx()) * reveal.value
                clipRect(
                    left = if (onLeft) 0f else size.width - shown,
                    right = if (onLeft) shown else size.width,
                ) {
                    this@drawWithContent.drawContent()
                }
            }
            // Clear of the screen edge and its rounded corners.
            .padding(vertical = 4.dp, horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (microphoneFirst) CapsuleMicrophone(action, listening, level, onAction, onClose, onTyping)
            Row(
                Modifier.weight(1f).surface(pill),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (typing)
                    BasicTextField(
                        typed,
                        onTyped,
                        modifier =
                            Modifier.weight(1f)
                                .focusRequester(inputFocus)
                                .padding(horizontal = 18.dp, vertical = textInset),
                        textStyle = style.copy(color = FtwTheme.colors.primary),
                        maxLines = 3,
                        cursorBrush = SolidColor(FtwTheme.colors.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { if (typed.isNotBlank()) onAction() }),
                        decorationBox = { field ->
                            Box {
                                if (typed.isEmpty())
                                    FtwText(text.ifBlank { TYPE_PROMPT }, style = style, alpha = 0.5f)
                                field()
                            }
                        },
                    )
                else
                    FtwText(
                        text,
                        style = style,
                        modifier =
                            Modifier.weight(1f)
                                .semantics {
                                    if (announce) liveRegion = LiveRegionMode.Polite
                                }
                                .padding(
                                    start = 18.dp,
                                    end = if (listening) 4.dp else 18.dp,
                                    top = textInset,
                                    bottom = textInset,
                                )
                                .heightIn(max = textMax)
                                .verticalScroll(textScroll),
                    )
                if (listening)
                    Box(
                        Modifier.size(CAPSULE_HEIGHT)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClickLabel = "Type instead", onClick = onTyping),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_hi_keyboard),
                            contentDescription = "Type instead",
                            tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
            }
            if (!microphoneFirst) CapsuleMicrophone(action, listening, level, onAction, onClose, onTyping)
        }
        when {
            choices.size == 1 ->
                CapsuleChips {
                    CapsuleChip(choices.single().label, selected = true) { onConfirm(choices.single().id) }
                    CapsuleChip("Cancel", onClick = onReject)
                }
            choices.isNotEmpty() -> ChoiceCard(choices, onConfirm, onReject)
            plan.isNotEmpty() -> PlanCard(plan, onRunPlan, onReject)
            done.isNotEmpty() -> DoneCard(done, onUndoStep)
        }
        if (actions.isNotEmpty())
            CapsuleChips { actions.forEach { CapsuleChip(it.label, onClick = it.run) } }
    }
}

/** Several choices: one card, one row each, with a way out at the bottom. */
@Composable
private fun ChoiceCard(
    choices: List<AssistantChoice>,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
) {
    val view = LocalView.current
    Column(Modifier.fillMaxWidth().surface(RoundedCornerShape(24.dp)).padding(vertical = 6.dp)) {
        choices.forEach { choice ->
            Column(
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        onConfirm(choice.id)
                    }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                FtwText(choice.label, style = rowStyle())
                if (choice.detail.isNotBlank())
                    FtwText(choice.detail, style = subStyle(), color = dimColor())
            }
        }
        FtwText(
            "None of these",
            style = rowStyle(),
            color = dimColor(),
            modifier =
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onReject)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** Several actions (N63): one row per step, ticked to start; only ticked ones run. */
@Composable
private fun PlanCard(plan: List<PlanStep>, onRun: (Set<Int>) -> Unit, onCancel: () -> Unit) {
    var ticked by remember(plan) { mutableStateOf(plan.map { it.index }.toSet()) }
    Column(Modifier.fillMaxWidth().surface(RoundedCornerShape(24.dp)).padding(vertical = 6.dp)) {
        plan.forEach { step ->
            val on = step.index in ticked
            StepRow(
                text = step.label,
                area = step.area,
                mark = if (on) R.drawable.ic_hi_check_circle else null,
                modifier = Modifier.toggleable(on, role = Role.Checkbox) {
                    ticked = if (on) ticked - step.index else ticked + step.index
                },
            )
        }
    }
    CapsuleChips {
        if (ticked.isNotEmpty()) CapsuleChip(if (ticked.size == 1) "Do this" else "Do these", selected = true) { onRun(ticked) }
        CapsuleChip("Cancel", onClick = onCancel)
    }
}

/** What Do these did: a tick per step that worked, and Undo while it can. */
@Composable
private fun DoneCard(done: List<PlanDone>, onUndo: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().surface(RoundedCornerShape(24.dp)).padding(vertical = 6.dp)) {
        done.forEach { step ->
            StepRow(
                text = step.text,
                area = step.area,
                mark = if (step.ok) R.drawable.ic_hi_check_circle else R.drawable.ic_hi_cancel_circle,
                trailing = step.receiptId?.let { id -> { CapsuleChip("Undo") { onUndo(id) } } },
            )
        }
    }
}

@Composable
private fun StepRow(
    text: String,
    area: String,
    @DrawableRes mark: Int?,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(22.dp).border(1.5.dp, FtwTheme.colors.primary.copy(alpha = if (mark == null) 0.35f else 0f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (mark != null) Icon(painterResource(mark), contentDescription = null, tint = FtwTheme.colors.primary, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            FtwText(text, style = rowStyle(), maxLines = 2)
            FtwText(area, style = subStyle(), color = dimColor())
        }
        trailing?.invoke()
    }
}

/** The sheet surface with a faint ink outline, so it separates from any app behind it. */
@Composable
private fun Modifier.surface(shape: Shape, color: Color = sheetSurface()): Modifier =
    clip(shape)
        .background(color)
        .border(0.7.dp, FtwTheme.colors.primary.copy(alpha = 0.12f), shape)

@Composable
private fun CapsuleMicrophone(
    action: String,
    listening: Boolean,
    level: () -> Float,
    onAction: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
) {
    val view = LocalView.current
    // Solid while it is listening or about to send, like the chat composer's button.
    val filled = listening || action == "Send"
    Box(
        Modifier.size(CAPSULE_HEIGHT)
            .graphicsLayer {
                val scale = if (listening) level() else 1f
                scaleX = scale
                scaleY = scale
            }
            .surface(CircleShape, if (filled) FtwTheme.colors.primary else sheetSurface())
            .combinedClickable(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onAction()
                },
                onLongClick = onTyping,
                onLongClickLabel = "Type instead",
            )
            .semantics {
                customActions =
                    listOf(
                        CustomAccessibilityAction("Close") {
                            onClose()
                            true
                        },
                        CustomAccessibilityAction("Type instead") {
                            onTyping()
                            true
                        },
                    )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(actionIcon(action)),
            contentDescription = action,
            tint = if (filled) FtwTheme.colors.primaryInverse else FtwTheme.colors.primary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@DrawableRes
private fun actionIcon(action: String): Int = when (action) {
    "Send" -> R.drawable.ic_hi_arrow_up
    "Cancel", "Close" -> R.drawable.ic_hi_close
    else -> R.drawable.ic_assistant_mic
}

@Composable
private fun CapsuleChips(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
    }
}

/** The app's chip, on the sheet surface because the chip's own fill is see-through. */
@Composable
private fun CapsuleChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    val view = LocalView.current
    Box(Modifier.surface(CircleShape)) {
        FtwChip(label, selected = selected) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            onClick()
        }
    }
}
