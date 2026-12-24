@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.vkpdeveloper.ftw.assistant

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.animation.Crossfade
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.MarkdownText
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.markdownPlainText
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_GAP
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_ICON_GAP
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_SIDE_PADDING
import com.vkpdeveloper.ftw.ui.compose.screens.home.SEARCH_ICON_SIZE
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.home.searchLabelStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.ui.graphics.TransformOrigin
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.edgeLight
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface
import kotlin.math.PI
import kotlin.math.sin

internal const val TYPE_PROMPT = "Type a question"

/** A chip in the answer card: a way forward from the answer. */
internal data class CapsuleAction(val label: String, val run: () -> Unit)

internal enum class BarMode { IDLE, LISTENING, THINKING, SPEAKING, TYPING }

/** What the card above the bar shows: a reply, a status line or an answer coming in. */
internal data class BarCard(
    val heard: String,
    val text: String,
    /** Read out by TalkBack. Partial answers are not. */
    val announce: Boolean,
    val choices: List<AssistantChoice>,
    val actions: List<CapsuleAction>,
    /** The card can be pulled up into the full chat. */
    val canChat: Boolean,
)

private val PILL = RoundedCornerShape(DOCK_HEIGHT / 2)
private val CARD = RoundedCornerShape(24.dp)
private val GLASS_CARD = RoundedCornerShape(28.dp)

/**
 * The assistant at the bottom of the screen, where the home dock sits: one
 * pill the full width, holding the words. Tapping it types; only then a round
 * button grows in beside it, the microphone or send. Over home it opens drawn
 * as the dock ([face]), the dock's round button shrinking into the pill; over
 * an app it rises from the bottom edge. A soft glow comes up behind it, and the
 * light on the pill's edge runs while it listens or thinks.
 *
 * An answer shows in a card above. Pulling the card up (or tapping its
 * handle) grows it over the whole screen and hands it to the chat
 * ([onExpanded]), so the chat looks like the card filling the page.
 */
@Composable
internal fun AssistantBar(
    face: DockFace?,
    /** False while opening and once closing: the bar shows as the dock, or out of sight. */
    shown: Boolean,
    mode: BarMode,
    pillText: String,
    placeholder: String,
    /** The voice's loudness, read only while drawing so the bar never recomposes at the mic's rate. */
    level: () -> Float,
    typed: String,
    card: BarCard?,
    seeing: String?,
    expanding: Boolean,
    onAction: () -> Unit,
    /** Opens the microphone, ends the talking while it listens, or cuts in on a spoken answer. */
    onMic: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onTyped: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
    onExpand: () -> Unit,
    onExpanded: () -> Unit,
) {
    val glass = isGlass
    // 0 = the dock (or below the screen), 1 = the bar. In Glass, rising over
    // an app overshoots a little, like a sheet of glass springing up.
    val open by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = spring(
            dampingRatio = if (glass && face == null) 0.68f else 0.85f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "assistantOpen",
    )
    fun glowTarget(): Float = when {
        !shown -> 0f
        mode == BarMode.LISTENING -> 0.75f + 0.25f * level()
        mode == BarMode.THINKING -> 0.85f
        else -> 0.6f
    }
    val glow = remember { Animatable(glowTarget()) }
    LaunchedEffect(shown, mode) {
        val spec = tween<Float>(if (shown) 420 else 220)
        snapshotFlow { glowTarget() }.collectLatest { glow.animateTo(it, spec) }
    }
    var cardBounds by remember { mutableStateOf(Rect.Zero) }
    val ink = FtwTheme.colors.primary

    Box(
        Modifier.fillMaxSize()
            // A tap anywhere off the bar closes it, like the system's own assistant.
            // Not while the card is turning into the chat.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = !expanding, onClick = onClose)
    ) {
        Canvas(Modifier.fillMaxWidth().height(320.dp).align(Alignment.BottomCenter)) {
            val strength = glow.value
            if (strength <= 0f) return@Canvas
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.55f to ink.copy(alpha = 0.05f * strength),
                    1f to ink.copy(alpha = 0.22f * strength),
                )
            )
        }
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = DOCK_SIDE_PADDING)
                .padding(bottom = DOCK_BOTTOM_MARGIN),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedVisibility(
                visible = card != null && shown && !expanding,
                enter = if (glass) {
                    fadeIn(tween(160)) +
                        scaleIn(
                            spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessMediumLow),
                            initialScale = 0.86f,
                            transformOrigin = TransformOrigin(0.5f, 1f),
                        ) +
                        slideInVertically(spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)) { it / 3 }
                } else {
                    fadeIn(tween(200)) + slideInVertically(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)) { it / 4 }
                },
                exit = if (glass) {
                    fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.92f, transformOrigin = TransformOrigin(0.5f, 1f))
                } else {
                    fadeOut(tween(160))
                },
            ) {
                // Holds the last card so it can fade out with its words still showing.
                var last by remember { mutableStateOf(card) }
                if (card != null) last = card
                last?.let {
                    AnswerCard(
                        card = it,
                        onConfirm = onConfirm,
                        onReject = onReject,
                        onExpand = onExpand,
                        modifier = Modifier.onGloballyPositioned { layout -> cardBounds = layout.boundsInRoot() },
                    )
                }
            }
            AnimatedVisibility(
                visible = seeing != null && shown && card == null,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(120)),
            ) {
                FtwText(
                    text = "Sees ${seeing.orEmpty()}",
                    style = subStyle(),
                    color = dimColor(),
                    maxLines = 1,
                    modifier = Modifier.padding(start = 18.dp),
                )
            }
            Bar(
                face = face,
                open = open,
                mode = mode,
                pillText = pillText,
                placeholder = placeholder,
                level = level,
                typed = typed,
                onAction = onAction,
                onClose = onClose,
                onTyping = onTyping,
                onTyped = onTyped,
            )
        }
        if (expanding) ExpandingCard(from = cardBounds, card = card, onExpanded = onExpanded)
    }
}

@Composable
private fun Bar(
    face: DockFace?,
    open: Float,
    mode: BarMode,
    pillText: String,
    placeholder: String,
    level: () -> Float,
    typed: String,
    onAction: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onTyped: (String) -> Unit,
) {
    val view = LocalView.current
    val inputFocus = remember { FocusRequester() }
    LaunchedEffect(mode) { if (mode == BarMode.TYPING) inputFocus.requestFocus() }
    // The dock's fill as it looks on home's black, made solid: the same over
    // home and over any app, and the glow behind never shows through.
    val surface = dockSurface().compositeOver(FtwTheme.colors.primaryInverse)
    val rise = if (face == null) (1f - open.coerceIn(0f, 1f)) else 0f
    val dockShown = if (face == null) 0f else (1f - open * 2f).coerceIn(0f, 1f)
    val barShown = if (face == null) 1f else ((open - 0.35f) / 0.65f).coerceIn(0f, 1f)
    val moving = mode == BarMode.LISTENING || mode == BarMode.THINKING
    val style = searchLabelStyle()
    val send = typed.isNotBlank()
    // How much of the round button is there: 1 while typing, or while it is
    // still the dock's own button. The pill gives up or takes back its room
    // as this moves, so it widens and narrows in one motion.
    val typingButton by animateFloatAsState(
        targetValue = if (mode == BarMode.TYPING) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow),
        label = "roundButton",
    )
    // The dock's button shrinks over the whole opening, not just the quick first half its icon fades in.
    val dockButton = if (face == null) 0f else (1f - open).coerceIn(0f, 1f)
    val slot = maxOf(typingButton, dockButton)
    val glass = isGlass
    val pillPress = remember { MutableInteractionSource() }

    Row(
        Modifier.fillMaxWidth()
            .graphicsLayer {
                translationY = rise * (DOCK_HEIGHT + DOCK_BOTTOM_MARGIN + 48.dp).toPx()
                alpha = if (face == null) open.coerceIn(0f, 1f) else 1f
            },
        verticalAlignment = Alignment.Bottom,
    ) {
        // The words: the search pill coming alive, then the whole width.
        Box(
            Modifier.weight(1f)
                .then(if (glass) Modifier.glassPress(pillPress, pressedScale = 1.03f) else Modifier)
                .heightIn(min = DOCK_HEIGHT)
                .then(if (open > 0.5f) Modifier.edgeLight(PILL, moving = moving, width = 1.2.dp) else Modifier)
                .then(
                    // Glass: the pill is a clear capsule. The light on its edge still runs while it listens.
                    if (glass) Modifier.glass(cornerRadius = DOCK_HEIGHT / 2).clip(PILL)
                    else Modifier.clip(PILL).background(surface)
                )
                .clickable(
                    interactionSource = pillPress,
                    indication = null,
                    // While listening too: a tap stops the voice and keeps its words to edit.
                    enabled = mode == BarMode.IDLE || mode == BarMode.LISTENING,
                    onClickLabel = TYPE_PROMPT,
                    onClick = onTyping,
                )
                .semantics { customActions = listOf(CustomAccessibilityAction("Close") { onClose(); true }) }
                .animateContentSize(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium)),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (face != null && dockShown > 0f) {
                PillRow(Modifier.graphicsLayer { alpha = dockShown }) {
                    Icon(
                        painterResource(face.pillIcon),
                        contentDescription = null,
                        tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                        modifier = Modifier.size(SEARCH_ICON_SIZE),
                    )
                    FtwText(face.label, style = style, alpha = 0.55f, maxLines = 1)
                }
            }
            PillRow(Modifier.graphicsLayer { alpha = barShown }) {
                Box(Modifier.size(SEARCH_ICON_SIZE), contentAlignment = Alignment.Center) {
                    if (mode == BarMode.LISTENING) Waveform(level)
                    else Spark(thinking = mode == BarMode.THINKING)
                }
                if (mode == BarMode.TYPING) {
                    // Words carried over from the voice start with the cursor after them.
                    var field by remember { mutableStateOf(TextFieldValue(typed, TextRange(typed.length))) }
                    if (field.text != typed) field = TextFieldValue(typed, TextRange(typed.length))
                    BasicTextField(
                        field,
                        {
                            field = it
                            onTyped(it.text)
                        },
                        modifier = Modifier.weight(1f).focusRequester(inputFocus).padding(end = 18.dp),
                        textStyle = style.copy(color = FtwTheme.colors.primary),
                        maxLines = 3,
                        cursorBrush = SolidColor(FtwTheme.colors.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { if (send) onAction() }),
                        decorationBox = { inner ->
                            Box {
                                if (typed.isEmpty()) FtwText(placeholder, style = style, alpha = 0.55f, maxLines = 1)
                                inner()
                            }
                        },
                    )
                } else {
                    val words = pillText.ifBlank { placeholder }
                    FtwText(
                        text = words,
                        style = style,
                        alpha = if (pillText.isBlank()) 0.55f else 0.9f,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 18.dp),
                    )
                }
            }
        }
        if (slot > 0f) {
            Spacer(Modifier.width(DOCK_GAP * slot))
            // The round button: the dock's view button shrinking away as the bar
            // opens, and later the microphone or send growing in while typing.
            // It keeps its full size and scales, so it stays round all the way.
            Box(Modifier.width(DOCK_HEIGHT * slot).height(DOCK_HEIGHT), contentAlignment = Alignment.Center) {
                val fill by animateColorAsState(
                    if (send && open > 0.5f) FtwTheme.colors.primary else surface,
                    animationSpec = tween(180),
                    label = "buttonFill",
                )
                val buttonPress = remember { MutableInteractionSource() }
                Box(
                    Modifier.requiredSize(DOCK_HEIGHT)
                        .graphicsLayer {
                            scaleX = slot
                            scaleY = slot
                        }
                        .then(
                            if (glass) {
                                Modifier.glassPress(buttonPress)
                                    .glass(
                                        cornerRadius = DOCK_HEIGHT / 2,
                                        tint = if (send && open > 0.5f) fill else Color.Unspecified,
                                    )
                                    .clip(CircleShape)
                            } else {
                                Modifier.clip(CircleShape).background(fill)
                            }
                        )
                        .clickable(
                            interactionSource = buttonPress,
                            indication = if (glass) null else LocalIndication.current,
                            enabled = mode == BarMode.TYPING,
                            onClickLabel = if (send) "Send" else "Speak",
                        ) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            onAction()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (face != null && dockShown > 0f) {
                        Icon(
                            painterResource(face.viewIcon),
                            contentDescription = null,
                            tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                            modifier = Modifier.size(22.dp).graphicsLayer { alpha = dockShown },
                        )
                    }
                    Crossfade(send, animationSpec = tween(160), label = "buttonIcon") { sending ->
                        Icon(
                            painterResource(if (sending) R.drawable.ic_hi_arrow_up else R.drawable.ic_assistant_mic),
                            contentDescription = if (sending) "Send" else "Speak",
                            tint = if (sending) FtwTheme.colors.primaryInverse else FtwTheme.colors.primary,
                            modifier = Modifier.size(20.dp).graphicsLayer { alpha = typingButton.coerceIn(0f, 1f) },
                        )
                    }
                }
            }
        }
    }
}

/** The pill's icon and words, placed exactly as the dock's search pill places them. */
@Composable
private fun PillRow(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = DOCK_HEIGHT)
            .padding(start = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DOCK_ICON_GAP),
        content = content,
    )
}

/** Bars that follow the voice. Only drawn while listening. */
@Composable
private fun Waveform(level: () -> Float) {
    val loud = remember { Animatable(level()) }
    LaunchedEffect(Unit) {
        val spec = spring<Float>(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium)
        snapshotFlow(level).collectLatest { loud.animateTo(it, spec) }
    }
    val phase by rememberInfiniteTransition(label = "voice").animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "voicePhase",
    )
    val ink = FtwTheme.colors.primary
    Canvas(Modifier.requiredSize(SEARCH_ICON_SIZE + 4.dp, SEARCH_ICON_SIZE)) {
        val bars = 4
        val barWidth = 3.dp.toPx()
        val gap = (size.width - bars * barWidth) / (bars - 1)
        for (i in 0 until bars) {
            val wave = 0.5f + 0.5f * sin(phase + i * 1.4f)
            val reach = 0.22f + 0.78f * (0.25f + 0.75f * loud.value) * (0.45f + 0.55f * wave)
            val height = size.height * reach.coerceIn(0.18f, 1f)
            drawRoundRect(
                color = ink,
                topLeft = Offset(i * (barWidth + gap), (size.height - height) / 2),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2),
            )
        }
    }
}

/** A four-point star: the assistant, at rest or thinking (turning slowly). */
@Composable
private fun Spark(thinking: Boolean) {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(thinking) {
        if (thinking) while (true) {
            turn.animateTo(turn.value + 90f, tween(700, easing = FastOutSlowInEasing))
        }
    }
    val ink = FtwTheme.colors.primary
    Canvas(Modifier.size(16.dp).graphicsLayer { rotationZ = turn.value }) {
        val c = center
        val r = size.minDimension / 2
        val waist = r * 0.22f
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(c.x, c.y - r)
            quadraticTo(c.x + waist, c.y - waist, c.x + r, c.y)
            quadraticTo(c.x + waist, c.y + waist, c.x, c.y + r)
            quadraticTo(c.x - waist, c.y + waist, c.x - r, c.y)
            quadraticTo(c.x - waist, c.y - waist, c.x, c.y - r)
            close()
        }
        drawPath(path, ink.copy(alpha = 0.85f))
    }
}

@Composable
private fun AnswerCard(
    card: BarCard,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // How far the card is pulled up, in px (negative is up).
    var pull by remember { mutableFloatStateOf(0f) }
    val pullFar = with(density) { 72.dp.toPx() }
    val configuration = LocalConfiguration.current
    val textMax = configuration.screenHeightDp.dp * 0.42f
    val scroll = rememberScrollState()
    LaunchedEffect(card.text) { if (!card.announce) scroll.scrollTo(scroll.maxValue) }
    val canChat by rememberUpdatedState(card.canChat)
    val expand by rememberUpdatedState(onExpand)
    fun pullBy(delta: Float) {
        pull = (pull + delta).coerceIn(-pullFar * 2, 0f)
    }
    suspend fun letGo(velocity: Float) {
        if (pull < -pullFar || velocity < -1200f) expand()
        else animate(pull, 0f, animationSpec = spring(dampingRatio = 0.8f)) { value, _ -> pull = value }
    }
    val drag = rememberDraggableState { delta -> if (canChat) pullBy(delta) }
    // A drag that starts on the answer scrolls it first; what the text can't
    // scroll (it is at its end, or too short to scroll) pulls the card.
    val textPull = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Already pulled up: moving down lowers the card before the text scrolls.
                if (!canChat || pull >= 0f || available.y <= 0f) return Offset.Zero
                val used = minOf(available.y, -pull)
                pullBy(used)
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!canChat || available.y >= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                pullBy(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!canChat || pull >= 0f) return Velocity.Zero
                letGo(available.y)
                return available
            }
        }
    }
    val glass = isGlass
    Column(
        modifier.fillMaxWidth()
            .offset { IntOffset(0, (pull * 0.5f).toInt()) }
            .then(
                if (glass) Modifier.glass(cornerRadius = 28.dp).clip(GLASS_CARD)
                else Modifier.edgeLight(CARD).clip(CARD).background(sheetSurface())
            )
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .draggable(
                state = drag,
                orientation = Orientation.Vertical,
                enabled = card.canChat,
                onDragStopped = { velocity -> letGo(velocity) },
            )
            .semantics {
                if (card.canChat) customActions = listOf(CustomAccessibilityAction("Open in chat") { onExpand(); true })
            }
            .padding(horizontal = 18.dp)
            .padding(top = if (card.canChat) 8.dp else 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (card.canChat) {
            Box(
                Modifier.fillMaxWidth()
                    .clickable(onClickLabel = "Open in chat", role = Role.Button, onClick = onExpand)
                    .padding(bottom = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(FtwTheme.colors.primary.copy(alpha = 0.25f)),
                )
            }
        }
        if (card.heard.isNotBlank()) FtwText(card.heard, style = subStyle(), color = dimColor(), maxLines = 2, overflow = TextOverflow.Ellipsis)
        MarkdownText(
            markdown = card.text,
            color = FtwTheme.colors.primary,
            style = rowStyle(),
            modifier = Modifier.fillMaxWidth()
                .semantics { if (card.announce) liveRegion = LiveRegionMode.Polite }
                .heightIn(max = textMax)
                .nestedScroll(textPull)
                .verticalScroll(scroll),
        )
        when {
            card.choices.size == 1 -> Chips {
                FtwChip(card.choices.single().label, selected = true) { onConfirm(card.choices.single().id) }
                FtwChip("Cancel", onClick = onReject)
            }
            card.choices.isNotEmpty() -> Column(Modifier.padding(top = 4.dp)) {
                card.choices.forEach { choice ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Button) { onConfirm(choice.id) }
                            .padding(vertical = 10.dp),
                    ) {
                        FtwText(choice.label, style = rowStyle())
                        if (choice.detail.isNotBlank()) FtwText(choice.detail, style = subStyle(), color = dimColor())
                    }
                }
                FtwText(
                    "None of these",
                    style = rowStyle(),
                    color = dimColor(),
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onReject).padding(vertical = 10.dp),
                )
            }
        }
        if (card.actions.isNotEmpty()) Chips { card.actions.forEach { FtwChip(it.label, onClick = it.run) } }
    }
}

@Composable
private fun Chips(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

/**
 * The card growing from where it sat to the whole screen, in the page's own
 * colour, with its words kept in place, so the chat opening under it reads as
 * this card becoming the chat.
 */
@Composable
private fun ExpandingCard(from: Rect, card: BarCard?, onExpanded: () -> Unit) {
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        grow.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
        onExpanded()
    }
    val page = FtwTheme.colors.primaryInverse
    val density = LocalDensity.current
    val plain = remember(card?.text) { card?.text?.let(::markdownPlainText) }
    // Every frame of the grow is read in layout and draw only, so the card
    // composes once instead of 340 ms of frames.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = with(density) { Rect(0f, 0f, maxWidth.toPx(), maxHeight.toPx()) }
        val start = if (from == Rect.Zero) full.copy(top = full.bottom * 0.6f) else from
        val surface = sheetSurface()
        val startRadius = if (isGlass) 28.dp else 24.dp
        Box(
            Modifier
                .layout { measurable, _ ->
                    val t = grow.value
                    val left = start.left + (full.left - start.left) * t
                    val top = start.top + (full.top - start.top) * t
                    val right = start.right + (full.right - start.right) * t
                    val bottom = start.bottom + (full.bottom - start.bottom) * t
                    // Whole pixels, as the size in dp rounded before.
                    val width = (right - left).toInt().coerceAtLeast(0)
                    val height = (bottom - top).toInt().coerceAtLeast(0)
                    val placeable = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { placeable.place(left.toInt(), top.toInt()) }
                }
                .graphicsLayer {
                    shape = RoundedCornerShape(lerp(startRadius, 0.dp, grow.value))
                    clip = true
                }
                .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(surface, page, grow.value)) }
        ) {
            if (card != null) {
                Column(
                    Modifier.statusBarsPadding()
                        .padding(horizontal = 20.dp)
                        .layout { measurable, constraints ->
                            val padTop = lerp(0.dp, 56.dp, grow.value).roundToPx()
                            val placeable = measurable.measure(constraints.offset(vertical = -padTop))
                            layout(placeable.width, placeable.height + padTop) { placeable.place(0, padTop) }
                        }
                        .graphicsLayer { alpha = 1f - grow.value * 0.4f },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Spacer(Modifier.height(16.dp))
                    if (card.heard.isNotBlank()) FtwText(card.heard, style = subStyle(), color = dimColor(), maxLines = 2)
                    FtwText(plain.orEmpty(), style = rowStyle(), maxLines = 12, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
