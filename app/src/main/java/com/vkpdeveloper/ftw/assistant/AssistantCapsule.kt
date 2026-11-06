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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface
import kotlinx.coroutines.launch

/** Height of the microphone circle and the one-line text pill beside it. */
private val CAPSULE_HEIGHT = 48.dp

internal const val TYPE_PROMPT = "Type a command"

/**
 * The assistant over other apps, drawn like the home dock: a round button
 * beside a pill, both on the sheet surface so they read over any app.
 * Choices and controls sit below as the app's chips.
 */
@Composable
internal fun AssistantCapsule(
    text: String,
    action: String,
    onLeft: Boolean,
    listening: Boolean,
    working: Boolean,
    typing: Boolean,
    typed: String,
    choices: List<AssistantChoice>,
    needsHelp: Boolean,
    onAction: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onTyped: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
    onHeight: (Int) -> Unit,
    onUndo: (() -> Unit)? = null,
) {
    var controls by remember { mutableStateOf(false) }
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
    LaunchedEffect(listening, working) {
        if (listening || working) controls = false
    }
    val expanded = controls || typing || choices.isNotEmpty() || needsHelp || onUndo != null
    val base = rowStyle()
    val style = base.copy(lineHeight = base.fontSize * 1.4f)
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    // Centres one line in the pill; a very large font size just gets a smaller margin.
    val textInset = ((CAPSULE_HEIGHT - lineHeight) / 2).coerceAtLeast(8.dp)
    val textScroll = rememberScrollState()
    LaunchedEffect(text) { textScroll.scrollTo(0) }
    val pill = RoundedCornerShape(CAPSULE_HEIGHT / 2)
    Column(
        Modifier.widthIn(min = 100.dp, max = 300.dp)
            .then(if (expanded) Modifier.width(300.dp) else Modifier.width(IntrinsicSize.Max))
            .onSizeChanged { onHeight(it.height) }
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
            .heightIn(max = 340.dp)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (microphoneFirst)
                CapsuleMicrophone(action, listening, onAction, onClose, onTyping) {
                    controls = !controls
                }
            FtwText(
                text,
                style = style,
                modifier =
                    Modifier.weight(1f)
                        .surface(pill)
                        .padding(horizontal = 18.dp, vertical = textInset)
                        .heightIn(max = lineHeight * 2)
                        .verticalScroll(textScroll),
            )
            if (!microphoneFirst)
                CapsuleMicrophone(action, listening, onAction, onClose, onTyping) {
                    controls = !controls
                }
        }
        if (typing)
            BasicTextField(
                typed,
                onTyped,
                modifier =
                    Modifier.fillMaxWidth()
                        .focusRequester(inputFocus)
                        .surface(pill)
                        .padding(horizontal = 18.dp, vertical = textInset),
                textStyle = style.copy(color = FtwTheme.colors.primary),
                maxLines = 2,
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                decorationBox = { field ->
                    Box {
                        // The pill above already asks when nothing else is showing.
                        if (typed.isBlank() && text != TYPE_PROMPT)
                            FtwText(TYPE_PROMPT, style = style, alpha = 0.5f)
                        field()
                    }
                },
            )
        if (!working && !listening && choices.isNotEmpty()) {
            CapsuleChips {
                choices.forEach { choice ->
                    CapsuleChip(choice.label) { onConfirm(choice.id) }
                }
                CapsuleChip("None of these", onClick = onReject)
            }
        }
        if (expanded) {
            CapsuleChips {
                CapsuleChip(action, selected = true, onClick = onAction)
                if (onUndo != null) CapsuleChip("Undo", onClick = onUndo)
                if (!working)
                    CapsuleChip(if (typing) "Use voice" else "Type instead", onClick = onTyping)
                if (action != "Close") CapsuleChip("Close", onClick = onClose)
            }
        }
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
    onAction: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onControls: () -> Unit,
) {
    val view = LocalView.current
    // Solid while it is listening or about to send, like the chat composer's button.
    val filled = listening || action == "Send"
    Box(
        Modifier.size(CAPSULE_HEIGHT)
            .surface(CircleShape, if (filled) FtwTheme.colors.primary else sheetSurface())
            .combinedClickable(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onAction()
                },
                onLongClick = onControls,
                onLongClickLabel = "Assistant options",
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
