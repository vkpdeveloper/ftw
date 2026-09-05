@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.vkpdeveloper.ftw.assistant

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.launch

private val capsuleBackground = Color(0xFF252729)
private val capsuleText = Color(0xFFFAFAFA)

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
    val expanded = controls || typing || choices.isNotEmpty() || needsHelp
    val style = FtwTheme.typography.textSmall.copy(fontSize = 14.sp, lineHeight = 20.sp)
    Column(
        Modifier.widthIn(min = 100.dp, max = 300.dp)
            .width(IntrinsicSize.Max)
            .onSizeChanged { onHeight(it.height) }
            .graphicsLayer {
                scaleX = bobble.value
                scaleY = bobble.value
                transformOrigin = TransformOrigin(if (onLeft) 0f else 1f, .5f)
            }
            .then(
                if (expanded)
                    Modifier.padding(vertical = 6.dp)
                        .background(capsuleBackground, RoundedCornerShape(20.dp))
                        .border(.7.dp, Color(0xFF626466), RoundedCornerShape(20.dp))
                else Modifier
            )
            .drawWithContent {
                val shown = 48.dp.toPx() + (size.width - 48.dp.toPx()) * reveal.value
                clipRect(
                    left = if (onLeft) 0f else size.width - shown,
                    right = if (onLeft) shown else size.width,
                ) {
                    this@drawWithContent.drawContent()
                }
            }
            .heightIn(max = 300.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(
                    if (expanded) Modifier
                    else
                        Modifier.drawBehind {
                            val inset = 6.dp.toPx()
                            drawRoundRect(
                                capsuleBackground,
                                topLeft = Offset(0f, inset),
                                size = Size(size.width, size.height - 2 * inset),
                                cornerRadius = CornerRadius(20.dp.toPx()),
                            )
                        }
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (microphoneFirst)
                CapsuleMicrophone(action, onAction, onClose, onTyping) { controls = !controls }
            Text(
                text,
                color = capsuleText,
                style = style,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 12.dp),
            )
            if (!microphoneFirst)
                CapsuleMicrophone(action, onAction, onClose, onTyping) { controls = !controls }
        }
        if (typing)
            BasicTextField(
                typed,
                onTyped,
                modifier =
                    Modifier.fillMaxWidth()
                        .focusRequester(inputFocus)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                textStyle = style.copy(color = capsuleText),
                cursorBrush = SolidColor(capsuleText),
                decorationBox = { field ->
                    Box {
                        if (typed.isBlank())
                            Text("Type a command", color = Color.LightGray, style = style)
                        field()
                    }
                },
            )
        if (!working && !listening) {
            choices.forEach { choice ->
                CapsuleAction(choice.label, style) { onConfirm(choice.id) }
            }
            if (choices.isNotEmpty()) CapsuleAction("None of these", style, onReject)
        }
        if (expanded) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                CapsuleAction(action, style, onAction)
                if (!working)
                    CapsuleAction(if (typing) "Use voice" else "Type instead", style, onTyping)
                CapsuleAction("Close", style, onClose)
            }
        }
    }
}

@Composable
private fun CapsuleMicrophone(
    action: String,
    onAction: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onControls: () -> Unit,
) {
    Box(
        Modifier.size(48.dp)
            .combinedClickable(
                onClick = onAction,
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
            painterResource(R.drawable.ic_assistant_mic),
            contentDescription = action,
            tint = capsuleText,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun CapsuleAction(label: String, style: TextStyle, onClick: () -> Unit) {
    Text(
        label,
        color = capsuleText,
        style = style,
        modifier =
            Modifier.heightIn(min = 48.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 12.dp),
    )
}
