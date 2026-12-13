package com.vkpdeveloper.ftw.ui.compose.screens.remote

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.link.LinkRemote
import com.vkpdeveloper.ftw.ui.compose.screens.remote.RemoteModel.Mode
import com.vkpdeveloper.ftw.ui.compose.screens.remote.RemoteModel.Status
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The computer remote: one hand, big targets, words over icons where words
 * fit. Media holds play and pause, previous, next, volume and a lock that
 * needs a hold; Slides is mostly one huge Next. While it can't work yet,
 * [onOpenComputers] and [onPair] lead to the settings that fix it.
 */
@Composable
fun RemoteScreen(model: RemoteModel, onBack: () -> Unit, onOpenComputers: () -> Unit, onPair: () -> Unit) {
    val view = LocalView.current
    val ready = model.status == Status.READY
    // A presenter's phone should not dim between slides.
    DisposableEffect(ready, model.mode) {
        view.keepScreenOn = ready && model.mode == Mode.SLIDES
        onDispose { view.keepScreenOn = false }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Header(model, onBack)
            if (!ready) {
                Waiting(model, onOpenComputers, onPair)
                return@Column
            }
            Spacer(Modifier.height(14.dp))
            ModeSwitch(model.mode, model::select)
            Spacer(Modifier.height(18.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (model.mode) {
                    Mode.MEDIA -> MediaPad(model)
                    Mode.SLIDES -> SlidesPad(model)
                }
            }
            Note(model.note ?: hint(model))
        }
    }
}

private fun hint(model: RemoteModel): String? {
    val computer = model.target?.name ?: "the computer"
    return when (model.mode) {
        Mode.MEDIA -> if (model.takesVolumeKey(true)) "Volume buttons change $computer's volume" else null
        Mode.SLIDES -> if (model.takesVolumeKey(false)) "Volume down: next · Volume up: back" else null
    }
}

// ── header ───────────────────────────────────────────────────────────────────

@Composable
private fun Header(model: RemoteModel, onBack: () -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val target = model.target
    val choices = model.computers
    val canPick = model.status == Status.READY && choices.size > 1
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp),
    ) {
        FtwText(
            text = "‹",
            style = FtwTheme.typography.textLarge,
            color = dim(),
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClickLabel = "Back", role = Role.Button, onClick = onBack)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .then(if (canPick) Modifier.clickable(onClickLabel = "Choose a computer", role = Role.Button) { picking = !picking } else Modifier)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            FtwText(
                text = if (model.status == Status.READY && target != null) target.name else "Remote",
                style = FtwTheme.typography.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = when {
                model.status != Status.READY || target == null -> "Your phone as a remote"
                canPick -> "${target.platformLabel} · tap to switch"
                else -> target.platformLabel
            }
            FtwText(text = sub, style = small(), color = dim())
        }
    }
    if (canPick && picking) {
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(surface(false)),
        ) {
            choices.forEach { computer ->
                val chosen = computer.fingerprint == target?.fingerprint
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(role = Role.Button) {
                            model.pick(computer)
                            picking = false
                        }
                        .padding(horizontal = 18.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        FtwText(text = computer.name, style = FtwTheme.typography.textMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        FtwText(text = computer.platformLabel, style = small(), color = dim())
                    }
                    if (chosen) FtwText(text = "✓", style = FtwTheme.typography.textMedium)
                }
            }
        }
    }
}

/** Calm words for every way the remote cannot work yet, and a button where the phone can fix it. */
@Composable
private fun Waiting(model: RemoteModel, onOpenComputers: () -> Unit, onPair: () -> Unit) {
    val name = model.otherName ?: "your computer"
    val (title, body) = when (model.status) {
        Status.OFF -> Pair(
            "Computers is off",
            "Turn on Connect to computers in Settings > Computers, then come back here.",
        )
        Status.UNPAIRED -> Pair(
            "No computer yet",
            "Pair a computer in Settings > Computers, then come back here.",
        )
        Status.NOT_ALLOWED -> Pair(
            "$name keeps its controls",
            "On $name, open CalmOS and turn on Let phone control this computer, under Settings > Your phone.",
        )
        else -> Pair(
            "Not connected",
            "Looking for $name. It connects on its own when both are on the same network.",
        )
    }
    // Only the computer can allow control, so that state has nothing to press here.
    val action: Pair<String, () -> Unit>? = when (model.status) {
        Status.OFF, Status.WAITING -> "Open Computers settings" to onOpenComputers
        Status.UNPAIRED -> "Pair a computer" to onPair
        else -> null
    }
    Column(
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 80.dp),
    ) {
        FtwText(text = title, style = FtwTheme.typography.textMedium)
        Spacer(Modifier.height(8.dp))
        FtwText(text = body, style = FtwTheme.typography.textSmall, color = dim())
        action?.let { (label, onClick) ->
            Spacer(Modifier.height(24.dp))
            WaitingButton(label, onClick)
        }
    }
}

@Composable
private fun WaitingButton(label: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(CircleShape)
            .background(FtwTheme.colors.primary)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        FtwText(text = label, style = FtwTheme.typography.textSmallBold, color = FtwTheme.colors.primaryInverse)
    }
}

// ── modes ────────────────────────────────────────────────────────────────────

@Composable
private fun ModeSwitch(mode: Mode, onSelect: (Mode) -> Unit) {
    val view = LocalView.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(CircleShape)
            .background(surface(false))
            .padding(4.dp),
    ) {
        listOf(Mode.MEDIA to "Media", Mode.SLIDES to "Slides").forEach { (value, label) ->
            val selected = value == mode
            val bg by animateColorAsState(if (selected) FtwTheme.colors.primary.copy(alpha = 0.18f) else Color.Transparent, label = "modeBg")
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(bg)
                    .clickable(role = Role.Tab, onClickLabel = label) {
                        if (!selected) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onSelect(value)
                    },
            ) {
                FtwText(
                    text = label,
                    style = if (selected) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
                    color = if (selected) FtwTheme.colors.primary else dim(),
                )
            }
        }
    }
}

@Composable
private fun MediaPad(model: RemoteModel) {
    Column(
        verticalArrangement = Arrangement.Bottom,
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 8.dp),
    ) {
        VolumeLine(model)
        Spacer(Modifier.height(18.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Pad("Previous", model.can(LinkRemote.PREV), Modifier.weight(1f).height(104.dp), onPress = { model.press(LinkRemote.PREV) }) { ink ->
                SkipGlyph(forward = false, color = ink)
            }
            Pad("Play or pause", model.can(LinkRemote.PLAY_PAUSE), Modifier.weight(1.4f).height(136.dp), strong = true, onPress = { model.press(LinkRemote.PLAY_PAUSE) }) { ink ->
                PlayPauseGlyph(color = ink)
            }
            Pad("Next", model.can(LinkRemote.NEXT), Modifier.weight(1f).height(104.dp), onPress = { model.press(LinkRemote.NEXT) }) { ink ->
                SkipGlyph(forward = true, color = ink)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Pad("Volume down", model.can(LinkRemote.VOLUME_DOWN), Modifier.weight(1f).height(76.dp), repeat = true, onPress = { model.press(LinkRemote.VOLUME_DOWN) }) { ink ->
                FtwText(text = "−", style = FtwTheme.typography.textLarge, color = ink)
            }
            Pad(if (model.muted == true) "Unmute" else "Mute", model.can(LinkRemote.MUTE), Modifier.weight(1f).height(76.dp), onPress = { model.press(LinkRemote.MUTE) }) { ink ->
                FtwText(text = if (model.muted == true) "Unmute" else "Mute", style = FtwTheme.typography.textSmall, color = ink)
            }
            Pad("Volume up", model.can(LinkRemote.VOLUME_UP), Modifier.weight(1f).height(76.dp), repeat = true, onPress = { model.press(LinkRemote.VOLUME_UP) }) { ink ->
                FtwText(text = "+", style = FtwTheme.typography.textLarge, color = ink)
            }
        }
        Spacer(Modifier.height(12.dp))
        HoldToLock(model.can(LinkRemote.LOCK), model.target?.name) { model.press(LinkRemote.LOCK) }
    }
}

/** The level where the computer reports it; draggable where it can be set. */
@Composable
private fun VolumeLine(model: RemoteModel) {
    val level = model.volume
    val settable = model.can(LinkRemote.VOLUME_SET) && level != null
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: level?.let { it / 100f }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        FtwText(text = "Volume", style = small(), color = dim(), modifier = Modifier.weight(1f))
        val value = when {
            model.muted == true -> "Muted"
            shown != null -> "${(shown * 100).toInt()}"
            else -> ""
        }
        FtwText(text = value, style = small(), color = dim())
    }
    if (shown == null) return
    val fill by animateFloatAsState(shown, animationSpec = tween(if (dragging != null) 0 else 180), label = "volume")
    val ink = FtwTheme.colors.primary
    val track = ink.copy(alpha = 0.12f)
    val bar = if (model.muted == true) ink.copy(alpha = 0.35f) else ink
    val currentModel by rememberUpdatedState(model)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .semantics { contentDescription = "Computer volume ${(shown * 100).toInt()}" }
            .then(
                if (!settable) Modifier
                else Modifier
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val at = (offset.x / size.width).coerceIn(0f, 1f)
                            currentModel.press(LinkRemote.VOLUME_SET, (at * 100).toInt())
                        }
                    }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset -> dragging = (offset.x / size.width).coerceIn(0f, 1f) },
                            onDragEnd = {
                                dragging?.let { currentModel.press(LinkRemote.VOLUME_SET, (it * 100).toInt()) }
                                dragging = null
                            },
                            onDragCancel = { dragging = null },
                            onHorizontalDrag = { change, _ ->
                                dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                            },
                        )
                    },
            ),
    ) {
        val y = size.height / 2
        val stroke = 6.dp.toPx()
        drawLine(track, Offset(stroke / 2, y), Offset(size.width - stroke / 2, y), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        val end = stroke / 2 + (size.width - stroke) * fill
        drawLine(bar, Offset(stroke / 2, y), Offset(end, y), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        if (settable) drawCircle(bar, radius = 9.dp.toPx(), center = Offset(end, y))
    }
}

/** Locking by accident would be rude, so the button fills while held and locks when full. */
@Composable
private fun HoldToLock(enabled: Boolean, computer: String?, onLock: () -> Unit) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var hint by remember { mutableStateOf(false) }
    val lock by rememberUpdatedState(onLock)
    val ink = FtwTheme.colors.primary
    val label = when {
        hint -> "Keep holding to lock"
        computer != null -> "Hold to lock $computer"
        else -> "Hold to lock"
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(CircleShape)
            .background(surface(false))
            .semantics { contentDescription = "Lock the computer. Touch and hold." }
            .then(
                if (!enabled) Modifier
                else Modifier.pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            hint = true
                            val fill: Job = scope.launch {
                                progress.snapTo(0f)
                                progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                lock()
                            }
                            tryAwaitRelease()
                            fill.cancel()
                            hint = false
                            scope.launch { progress.animateTo(0f, tween(200)) }
                        },
                    )
                },
            ),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(ink.copy(alpha = 0.22f), size = size.copy(width = size.width * progress.value))
        }
        FtwText(
            text = label,
            style = FtwTheme.typography.textSmall,
            color = if (enabled) ink else ink.copy(alpha = 0.25f),
        )
    }
}

@Composable
private fun SlidesPad(model: RemoteModel) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 8.dp),
    ) {
        Pad("Next slide", model.can(LinkRemote.SLIDE_NEXT), Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(36.dp), onPress = { model.press(LinkRemote.SLIDE_NEXT) }) { ink ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                FtwText(text = "Next", style = FtwTheme.typography.timeText, color = ink)
                FtwText(text = "Tap anywhere here", style = small(), color = ink.copy(alpha = ink.alpha * 0.5f))
            }
        }
        Pad("Previous slide", model.can(LinkRemote.SLIDE_PREV), Modifier.fillMaxWidth().height(88.dp), onPress = { model.press(LinkRemote.SLIDE_PREV) }) { ink ->
            FtwText(text = "Back", style = FtwTheme.typography.textMedium, color = ink)
        }
        val start = model.can(LinkRemote.SLIDES_START)
        val end = model.can(LinkRemote.SLIDES_END)
        if (start || end) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                if (start) {
                    Pad("Start the slideshow", true, Modifier.weight(1f).height(56.dp), onPress = { model.press(LinkRemote.SLIDES_START) }) { ink ->
                        FtwText(text = "Start", style = FtwTheme.typography.textSmall, color = ink)
                    }
                }
                if (end) {
                    Pad("End the slideshow", true, Modifier.weight(1f).height(56.dp), onPress = { model.press(LinkRemote.SLIDES_END) }) { ink ->
                        FtwText(text = "End", style = FtwTheme.typography.textSmall, color = ink)
                    }
                }
            }
        }
    }
}

// ── parts ────────────────────────────────────────────────────────────────────

/**
 * A big touch target. Ticks on press (Android's own touch feedback, so the
 * system's haptics switch applies). With [repeat], holding it presses again
 * and again, like a volume button.
 */
@Composable
private fun Pad(
    label: String,
    enabled: Boolean,
    modifier: Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    strong: Boolean = false,
    repeat: Boolean = false,
    onPress: () -> Unit,
    content: @Composable BoxScope.(Color) -> Unit,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val press by rememberUpdatedState(onPress)
    val source = remember { MutableInteractionSource() }
    val clicked by source.collectIsPressedAsState()
    var held by remember { mutableStateOf(false) }
    val pressed = clicked || held
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(90), label = "padScale")
    val ink = FtwTheme.colors.primary
    val bg = when {
        strong && enabled -> ink.copy(alpha = if (pressed) 0.8f else 1f)
        else -> surface(pressed)
    }
    val fg = when {
        !enabled -> ink.copy(alpha = 0.25f)
        strong -> FtwTheme.colors.primaryInverse
        else -> ink
    }
    val fire = {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        press()
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .background(bg)
            .semantics { contentDescription = label }
            .then(
                when {
                    !enabled -> Modifier
                    repeat -> Modifier.pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                held = true
                                fire()
                                val again = scope.launch {
                                    delay(REPEAT_AFTER_MS)
                                    while (true) {
                                        fire()
                                        delay(REPEAT_EVERY_MS)
                                    }
                                }
                                tryAwaitRelease()
                                again.cancel()
                                held = false
                            },
                        )
                    }
                    else -> Modifier.clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = label, onClick = fire)
                },
            ),
    ) { content(fg) }
}

@Composable
private fun Note(text: String?) {
    FtwText(
        text = text.orEmpty(),
        style = small(),
        color = dim(),
        textAlign = TextAlign.Center,
        maxLines = 2,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(top = 6.dp, bottom = 14.dp),
    )
}

@Composable
private fun PlayPauseGlyph(color: Color, size: Dp = 44.dp) {
    Canvas(Modifier.size(width = size, height = size * 0.6f)) {
        val h = this.size.height
        val w = this.size.width
        val play = Path().apply {
            moveTo(0f, 0f)
            lineTo(w * 0.42f, h / 2)
            lineTo(0f, h)
            close()
        }
        drawPath(play, color)
        val bar = w * 0.13f
        drawRect(color, topLeft = Offset(w * 0.58f, 0f), size = androidx.compose.ui.geometry.Size(bar, h))
        drawRect(color, topLeft = Offset(w - bar, 0f), size = androidx.compose.ui.geometry.Size(bar, h))
    }
}

@Composable
private fun SkipGlyph(forward: Boolean, color: Color, size: Dp = 34.dp) {
    Canvas(Modifier.size(width = size, height = size * 0.6f)) {
        val h = this.size.height
        val w = this.size.width
        val bar = w * 0.12f
        // Drawn facing forward, mirrored for previous.
        fun x(value: Float) = if (forward) value else w - value
        listOf(0f, w * 0.38f).forEach { start ->
            val triangle = Path().apply {
                moveTo(x(start), 0f)
                lineTo(x(start + w * 0.44f), h / 2)
                lineTo(x(start), h)
                close()
            }
            drawPath(triangle, color)
        }
        drawRect(color, topLeft = Offset(if (forward) w - bar else 0f, 0f), size = androidx.compose.ui.geometry.Size(bar, h))
    }
}

@Composable
private fun surface(pressed: Boolean): Color = FtwTheme.colors.primary.copy(alpha = if (pressed) 0.16f else 0.08f)

@Composable
private fun dim(): Color = FtwTheme.colors.primary.copy(alpha = 0.5f)

@Composable
private fun small() = FtwTheme.typography.textSmall.let { it.copy(fontSize = it.fontSize * 0.78f) }

private const val HOLD_MS = 900
private const val REPEAT_AFTER_MS = 420L
private const val REPEAT_EVERY_MS = 140L
