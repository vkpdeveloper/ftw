@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.vkpdeveloper.ftw.assistant

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.lerp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.helper.rememberAnimationsOff
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.MarkdownText
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_GAP
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_ICON_GAP
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_SIDE_PADDING
import com.vkpdeveloper.ftw.ui.compose.screens.home.SEARCH_ICON_SIZE
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.home.searchLabelStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.raisedColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subInk
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.edgeLight
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

internal const val TYPE_PROMPT = "Type a question"

/** A way forward from the answer, under it. */
internal data class CapsuleAction(val label: String, val run: () -> Unit)

internal enum class BarMode {
    IDLE,

    /** The microphone was asked for but does not hear yet, so nobody starts talking too early. */
    OPENING,
    LISTENING,
    THINKING,
    SPEAKING,
    TYPING,
}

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
    /** The first action is the one way out of a problem, so it is drawn as the main button. */
    val leads: Boolean = !canChat && choices.isEmpty(),
)

/** An answer this short is set large. */
private const val SHORT_ANSWER = 80

internal fun isShortAnswer(text: String) = text.length <= SHORT_ANSWER && '\n' !in text

/**
 * The card as it shows. The first few words of an answer wait until it is
 * clear whether it stays short (set large) or runs on (set to read), so the
 * words never change size under the reader. A tool's label ("Checking your
 * tasks…") is short too: it belongs in the pill, see [pillLabel].
 */
internal fun cardShown(mode: BarMode, card: BarCard?): BarCard? =
    card?.takeUnless { mode == BarMode.THINKING && !it.announce && it.choices.isEmpty() && isShortAnswer(it.text) }

/** What the pill says about the state, when it isn't showing the user's own words. */
internal fun pillLabel(mode: BarMode, pillText: String, placeholder: String, card: BarCard?): String {
    val choices = card?.choices?.size ?: 0
    return when (mode) {
        BarMode.OPENING -> pillText.ifBlank { "Opening the mic…" }
        BarMode.LISTENING -> when (choices) {
            0 -> "Listening…"
            1 -> "Say yes or no"
            else -> "Say which one"
        }
        BarMode.THINKING -> when {
            cardShown(mode, card) != null -> "Answering…"
            card != null && card.text.endsWith("…") -> card.text
            else -> pillText.ifBlank { "Thinking…" }
        }
        BarMode.SPEAKING -> "Speaking…"
        BarMode.IDLE -> if (choices > 0) "Waiting for your answer" else pillText.ifBlank { placeholder }
        BarMode.TYPING -> placeholder
    }
}

private val PILL = RoundedCornerShape(DOCK_HEIGHT / 2)
private val CARD = RoundedCornerShape(24.dp)
private val GLASS_CARD = RoundedCornerShape(28.dp)
private val CARD_PADDING = 20.dp

/** The card's top, with the question in it: also a target for opening the chat. */
private val CARD_TOP = 48.dp

/** Wider than this, lines get too long to read and buttons too far apart. */
private val MAX_WIDTH = 640.dp
private val BUTTONS_WIDTH = 420.dp

/** Less room than this above the keyboard is no use to an answer. */
private val MIN_CARD_ROOM = 150.dp

/** A phone on its side. */
private val LOW_WINDOW = 480.dp

/**
 * The assistant at the bottom of the screen, where the home dock sits: a pill
 * with the words and a round microphone button. Over home it opens drawn as
 * the dock ([face]), whose view button turns into the microphone; over an app
 * it rises from the bottom edge.
 *
 * Every state reads without motion, for e-ink and for phones with animations
 * removed: the pill has its own sign and words for each, and the button is
 * filled only while the microphone hears. What moves follows the voice, and
 * nothing moves at rest.
 *
 * An answer shows in a card above. Pulling the card up (or tapping its top)
 * grows it over the whole screen and hands it to the chat ([onExpanded]), so
 * the chat looks like the card filling the page.
 */
@Composable
internal fun AssistantBar(
    face: DockFace?,
    /** False while opening and once closing: the bar shows as the dock, or out of sight. */
    shown: Boolean,
    mode: BarMode,
    /**
     * While listening, what the user has said so far, and only that. Otherwise
     * a status, or blank: the bar has its own words for each state.
     */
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
    /** What was just asked, kept in sight in the pill until the answer's card takes it over. */
    heard: String = "",
) {
    val glass = isGlass
    val still = rememberAnimationsOff()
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
    // The one thing that follows the voice; the glow, the bars and the button's
    // ring all read it while drawing.
    val voice = remember { Animatable(0f) }
    val follow = shown && mode == BarMode.LISTENING && !still
    LaunchedEffect(follow) {
        val spec = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
        if (follow) snapshotFlow { level().coerceIn(0f, 1f) }.collectLatest { voice.animateTo(it, spec) }
        else voice.animateTo(0f, spec)
    }
    val glow by animateFloatAsState(
        targetValue = when {
            !shown -> 0f
            mode == BarMode.LISTENING || mode == BarMode.THINKING || mode == BarMode.SPEAKING -> 0.7f
            else -> 0.45f
        },
        animationSpec = tween(if (shown) 420 else 220),
        label = "glow",
    )
    var cardBounds by remember { mutableStateOf(Rect.Zero) }
    var cardScrolled by remember { mutableIntStateOf(0) }
    val ink = FtwTheme.colors.primary
    val answer = cardShown(mode, card)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val window = maxHeight
        // A tap anywhere off the bar closes it, like the system's own assistant.
        // Behind the bar rather than around it, so a screen reader does not
        // take the answer's words for a button that closes.
        // Not while the card is turning into the chat.
        Box(
            Modifier.fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !expanding,
                    onClickLabel = "Close",
                    onClick = onClose,
                )
                .semantics { contentDescription = "Outside the assistant" },
        )
        Canvas(Modifier.fillMaxWidth().height(320.dp).align(Alignment.BottomCenter)) {
            val strength = glow * (1f + 0.45f * voice.value)
            if (strength <= 0f) return@Canvas
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.55f to ink.copy(alpha = 0.05f * strength),
                    1f to ink.copy(alpha = 0.22f * strength),
                )
            )
        }
        val sides = if (face == null) WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal) else WindowInsets(0)
        val bottom = WindowInsets.navigationBars.union(WindowInsets.ime)
        val density = LocalDensity.current
        val top = WindowInsets.statusBars
        // On a low screen the keyboard can leave no room for an answer; the field matters more.
        val cardFits by remember(density, window, bottom, top) {
            derivedStateOf {
                val room = with(density) { window - (bottom.getBottom(density) + top.getTop(density)).toDp() }
                room - DOCK_HEIGHT - DOCK_BOTTOM_MARGIN >= MIN_CARD_ROOM
            }
        }
        // Over home the bar starts exactly as wide as the dock and gathers in as it opens.
        val full = maxWidth - DOCK_SIDE_PADDING * 2
        val narrow = minOf(full, MAX_WIDTH)
        val barWidth = if (face == null) narrow else lerp(full, narrow, open.coerceIn(0f, 1f))
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(bottom.union(top).union(sides))
                .padding(horizontal = DOCK_SIDE_PADDING)
                .padding(top = 8.dp, bottom = DOCK_BOTTOM_MARGIN),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(
                visible = answer != null && shown && !expanding && cardFits,
                // Gets what the bar leaves over, so it can never push the bar down or run off the top.
                modifier = Modifier.weight(1f, fill = false)
                    .widthIn(max = MAX_WIDTH)
                    .heightIn(max = if (window < 640.dp) window else window * 0.62f),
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
                var last by remember { mutableStateOf(answer) }
                if (answer != null) last = answer
                last?.let {
                    AnswerCard(
                        card = it,
                        // The voice is reading it out already.
                        announce = it.announce && mode != BarMode.SPEAKING,
                        low = window < LOW_WINDOW,
                        onConfirm = onConfirm,
                        onReject = onReject,
                        onExpand = { scrolled ->
                            cardScrolled = scrolled
                            onExpand()
                        },
                        modifier = Modifier.onGloballyPositioned { layout -> cardBounds = layout.boundsInRoot() },
                    )
                }
            }
            AnimatedVisibility(
                visible = seeing != null && shown && card == null && mode != BarMode.TYPING,
                modifier = Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth(),
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(120)),
            ) {
                // On its own surface: the app behind can be any colour.
                Box(Modifier.fillMaxWidth()) {
                    FtwText(
                        text = "Sees ${seeing.orEmpty()}",
                        style = subStyle(),
                        color = subInk(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .then(if (glass) Modifier.glass(cornerRadius = 16.dp, tint = readingTint()) else Modifier.clip(PILL).background(barSurface()))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            Bar(
                face = face,
                open = open,
                mode = mode,
                words = if (mode == BarMode.LISTENING) pillText else "",
                label = pillLabel(mode, pillText, placeholder, card),
                heard = if (mode == BarMode.THINKING && answer == null) heard.ifBlank { card?.heard.orEmpty() } else "",
                wordsMax = (window * 0.3f).coerceAtMost(150.dp),
                voice = { voice.value },
                still = still,
                typed = typed,
                onAction = onAction,
                onMic = onMic,
                onClose = onClose,
                onTyping = onTyping,
                onTyped = onTyped,
                modifier = Modifier.requiredWidth(barWidth),
            )
        }
        if (expanding) ExpandingCard(from = cardBounds, card = card, scrolled = cardScrolled, onExpanded = onExpanded)
    }
}

/**
 * The dock's fill as it looks on home's black, made solid: the same over home
 * and over any app, and the glow behind never shows through.
 */
@Composable
private fun barSurface(): Color = dockSurface().compositeOver(FtwTheme.colors.primaryInverse)

/** Glass lets the app behind through, which is fine for a button and too busy under words. */
@Composable
private fun readingTint(): Color = sheetSurface().copy(alpha = 0.72f)

@Composable
private fun Bar(
    face: DockFace?,
    open: Float,
    mode: BarMode,
    words: String,
    label: String,
    heard: String,
    wordsMax: Dp,
    voice: () -> Float,
    still: Boolean,
    typed: String,
    onAction: () -> Unit,
    onMic: () -> Unit,
    onClose: () -> Unit,
    onTyping: () -> Unit,
    onTyped: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val inputFocus = remember { FocusRequester() }
    LaunchedEffect(mode) { if (mode == BarMode.TYPING) inputFocus.requestFocus() }
    val surface = barSurface()
    val rise = if (face == null) (1f - open.coerceIn(0f, 1f)) else 0f
    val dockShown = if (face == null) 0f else (1f - open * 2f).coerceIn(0f, 1f)
    val barShown = if (face == null) 1f else ((open - 0.35f) / 0.65f).coerceIn(0f, 1f)
    val style = searchLabelStyle()
    val send = mode == BarMode.TYPING && typed.isNotBlank()
    val glass = isGlass
    val pillPress = remember { MutableInteractionSource() }

    Row(
        modifier.graphicsLayer {
            translationY = rise * (DOCK_HEIGHT + DOCK_BOTTOM_MARGIN + 48.dp).toPx()
            alpha = if (face == null) open.coerceIn(0f, 1f) else 1f
        },
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(
            Modifier.weight(1f)
                .then(if (glass) Modifier.glassPress(pillPress, pressedScale = 1.03f) else Modifier)
                .heightIn(min = DOCK_HEIGHT)
                .then(if (open > 0.5f) Modifier.edgeLight(PILL, moving = mode == BarMode.THINKING && !still, width = 1.2.dp) else Modifier)
                .then(
                    if (glass) Modifier.glass(cornerRadius = DOCK_HEIGHT / 2, tint = readingTint()).clip(PILL)
                    else Modifier.clip(PILL).background(surface)
                )
                .clickable(
                    interactionSource = pillPress,
                    indication = null,
                    // While listening too: a tap stops the voice and keeps its words to edit.
                    enabled = mode != BarMode.THINKING && mode != BarMode.TYPING,
                    onClickLabel = TYPE_PROMPT,
                    onClick = onTyping,
                )
                .semantics { customActions = listOf(CustomAccessibilityAction("Close") { onClose(); true }) }
                // Grows from its bottom line, so the newest words are never the ones cut off meanwhile.
                .animateContentSize(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium), Alignment.BottomStart),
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
            PillRow(Modifier.graphicsLayer { alpha = barShown }, vertical = if (heard.isBlank()) 14.dp else 8.dp) {
                Box(Modifier.size(SEARCH_ICON_SIZE), contentAlignment = Alignment.Center) {
                    when (mode) {
                        BarMode.OPENING, BarMode.LISTENING -> Waveform(hearing = mode == BarMode.LISTENING, voice)
                        BarMode.SPEAKING -> Icon(
                            painterResource(R.drawable.ic_assistant_speaking),
                            contentDescription = null,
                            tint = FtwTheme.colors.primary.copy(alpha = 0.9f),
                            modifier = Modifier.size(SEARCH_ICON_SIZE),
                        )
                        BarMode.IDLE, BarMode.THINKING, BarMode.TYPING -> Spark(turning = mode == BarMode.THINKING && !still)
                    }
                }
                val content = Modifier.weight(1f).padding(end = 18.dp)
                when {
                    mode == BarMode.TYPING -> {
                        // Words carried over from the voice start with the cursor after them.
                        var field by remember { mutableStateOf(TextFieldValue(typed, TextRange(typed.length))) }
                        if (field.text != typed) field = TextFieldValue(typed, TextRange(typed.length))
                        BasicTextField(
                            field,
                            {
                                field = it
                                onTyped(it.text)
                            },
                            modifier = content.focusRequester(inputFocus),
                            textStyle = style.copy(color = FtwTheme.colors.primary, textDirection = TextDirection.Content),
                            maxLines = 3,
                            cursorBrush = SolidColor(FtwTheme.colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { if (send) onAction() }),
                            decorationBox = { inner ->
                                Box {
                                    if (typed.isEmpty()) FtwText(label, style = style, color = subInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    inner()
                                }
                            },
                        )
                    }
                    words.isNotBlank() -> SpokenWords(words, wordsMax, content)
                    else -> Column(content) {
                        if (heard.isNotBlank()) {
                            FtwText(heard, style = subStyle().copy(textDirection = TextDirection.Content), color = subInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FtwText(
                            text = label,
                            style = style,
                            color = if (mode == BarMode.IDLE || mode == BarMode.OPENING) subInk() else FtwTheme.colors.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(DOCK_GAP))
        MicButton(
            mode = mode,
            send = send,
            face = face,
            dockShown = dockShown,
            barShown = barShown,
            surface = surface,
            voice = voice,
            onClick = if (send) onAction else onMic,
        )
    }
}

/**
 * The user's words as they are heard. Past [max] the oldest lines scroll away
 * at the top: it is the newest ones they need to check.
 */
@Composable
private fun SpokenWords(words: String, max: Dp, modifier: Modifier) {
    // Reversed: resting at 0 is the bottom, so new words stay in view by themselves.
    val scroll = rememberScrollState()
    Box(modifier.heightIn(max = max).scrollFade(scroll, reversed = true).verticalScroll(scroll, reverseScrolling = true)) {
        FtwText(
            words,
            style = FtwTheme.typography.textMedium.copy(lineHeight = 1.2.em, textDirection = TextDirection.Content),
        )
    }
}

/**
 * The dock's round view button, turned into the microphone. Filled while it
 * hears: a tap then ends the talking. While typing it is the microphone until
 * there are words to send.
 */
@Composable
private fun MicButton(
    mode: BarMode,
    send: Boolean,
    face: DockFace?,
    dockShown: Float,
    barShown: Float,
    surface: Color,
    voice: () -> Float,
    onClick: () -> Unit,
) {
    val view = LocalView.current
    val glass = isGlass
    val ink = FtwTheme.colors.primary
    // The fill sits inside the button's own dark or light circle, so it stands
    // out over a white app as well as over home's black.
    val filled by animateFloatAsState(
        if (send || mode == BarMode.LISTENING) 1f else 0f,
        animationSpec = tween(180),
        label = "buttonFill",
    )
    val press = remember { MutableInteractionSource() }
    val name = when {
        send -> "Send"
        mode == BarMode.OPENING -> "Opening the microphone"
        mode == BarMode.LISTENING -> "Done talking"
        mode == BarMode.SPEAKING -> "Stop and speak"
        else -> "Speak"
    }
    Box(
        Modifier.size(DOCK_HEIGHT)
            .then(
                if (glass) {
                    Modifier.glassPress(press)
                        .glass(cornerRadius = DOCK_HEIGHT / 2, tint = readingTint())
                        .clip(CircleShape)
                } else {
                    Modifier.clip(CircleShape).background(surface)
                }
            )
            .drawBehind {
                // It swells with the voice: the phone is hearing something.
                if (filled > 0f) drawCircle(ink, radius = (19.dp + 5.dp * voice()).toPx(), alpha = filled * barShown)
            }
            .clickable(
                interactionSource = press,
                indication = if (glass) null else LocalIndication.current,
                // There is nothing to say to it until the answer is there.
                enabled = mode != BarMode.THINKING && mode != BarMode.OPENING,
                role = Role.Button,
            ) {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (face != null && dockShown > 0f) {
            Icon(
                painterResource(face.viewIcon),
                contentDescription = null,
                tint = ink.copy(alpha = 0.85f),
                modifier = Modifier.size(22.dp).graphicsLayer { alpha = dockShown },
            )
        }
        val sign = when {
            send -> MicSign.SEND
            mode == BarMode.LISTENING -> MicSign.DONE
            else -> MicSign.MIC
        }
        Crossfade(sign, animationSpec = tween(160), label = "buttonIcon", modifier = Modifier.graphicsLayer { alpha = barShown }) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                when (it) {
                    MicSign.SEND -> Icon(painterResource(R.drawable.ic_hi_arrow_up), null, Modifier.size(20.dp), FtwTheme.colors.primaryInverse)
                    MicSign.DONE -> Box(Modifier.size(13.dp).clip(RoundedCornerShape(3.dp)).background(FtwTheme.colors.primaryInverse))
                    MicSign.MIC -> Icon(
                        painterResource(R.drawable.ic_assistant_mic),
                        contentDescription = null,
                        tint = ink.copy(alpha = if (mode == BarMode.THINKING || mode == BarMode.OPENING) 0.35f else 1f),
                    )
                }
            }
        }
    }
}

private enum class MicSign { MIC, DONE, SEND }

/** The pill's icon and words, placed exactly as the dock's search pill places them. */
@Composable
private fun PillRow(modifier: Modifier = Modifier, vertical: Dp = 14.dp, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = DOCK_HEIGHT)
            .padding(start = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2, top = vertical, bottom = vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DOCK_ICON_GAP),
        content = content,
    )
}

/** How tall each bar stands in silence, and how much of the voice it takes on. */
private val WAVE_REST = floatArrayOf(0.32f, 0.6f, 0.42f, 0.28f)
private val WAVE_REACH = floatArrayOf(0.65f, 1f, 0.85f, 0.55f)

/** Four dots while the microphone opens; once it is [hearing], bars as tall as the voice is loud. */
@Composable
private fun Waveform(hearing: Boolean, voice: () -> Float) {
    val awake by animateFloatAsState(if (hearing) 1f else 0f, tween(160), label = "awake")
    val ink = FtwTheme.colors.primary
    Canvas(Modifier.requiredSize(SEARCH_ICON_SIZE + 4.dp, SEARCH_ICON_SIZE)) {
        val barWidth = 3.5.dp.toPx()
        val gap = (size.width - WAVE_REST.size * barWidth) / (WAVE_REST.size - 1)
        WAVE_REST.forEachIndexed { i, rest ->
            val reach = rest + (1f - rest) * WAVE_REACH[i] * voice()
            val height = (size.height * reach * awake).coerceIn(barWidth, size.height)
            drawRoundRect(
                color = ink.copy(alpha = ink.alpha * (0.5f + 0.5f * awake)),
                topLeft = Offset(i * (barWidth + gap), (size.height - height) / 2),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2),
            )
        }
    }
}

/** A four-point star: the assistant, at rest or thinking ([turning] slowly). */
@Composable
private fun Spark(turning: Boolean) {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(turning) {
        if (turning) while (true) {
            turn.animateTo(turn.value + 90f, tween(700, easing = FastOutSlowInEasing))
        }
    }
    val ink = FtwTheme.colors.primary
    Canvas(Modifier.size(16.dp).graphicsLayer { rotationZ = turn.value }) {
        val c = center
        val r = size.minDimension / 2
        val waist = r * 0.22f
        val path = Path().apply {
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

/** The answer's own size: large when it is a line or two, the chat's size when it is there to read. */
@Composable
private fun answerStyle(text: String): TextStyle {
    val type = FtwTheme.typography
    val size = if (isShortAnswer(text)) type.textMedium.fontSize * 1.15f else type.textSmall.fontSize * 0.94f
    return type.textSmall.copy(fontSize = size, lineHeight = 1.3.em, textDirection = TextDirection.Content)
}

/** What the user asked, small above the answer. */
@Composable
private fun Question(heard: String, modifier: Modifier = Modifier) = FtwText(
    heard,
    style = subStyle().copy(textDirection = TextDirection.Content),
    color = subInk(),
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier,
)

@Composable
private fun AnswerCard(
    card: BarCard,
    announce: Boolean,
    low: Boolean,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
    onExpand: (scrolled: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // How far the card is pulled up, in px (negative is up).
    var pull by remember { mutableFloatStateOf(0f) }
    val pullFar = with(density) { 72.dp.toPx() }
    // A new question starts at the top. An answer coming in stays there too: it is read from its first line.
    val scroll = remember(card.heard, card.choices) { ScrollState(0) }
    val canChat by rememberUpdatedState(card.canChat)
    val expand by rememberUpdatedState { onExpand(scroll.value) }
    fun pullBy(delta: Float) {
        pull = (pull + delta).coerceIn(-pullFar * 2, 0f)
    }
    suspend fun letGo(velocity: Float) {
        if (pull < -pullFar || velocity < -1200f) expand()
        else animate(pull, 0f, animationSpec = spring(dampingRatio = 0.8f)) { value, _ -> pull = value }
    }
    val drag = rememberDraggableState { delta -> if (canChat) pullBy(delta) }
    // A drag that starts on the answer scrolls it first; what the text can't
    // scroll (it is at its end, or too short to scroll) pulls the card. Only a
    // finger does: a screen reader or a wheel has no letting go to lower it again.
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    val textPull = remember(scroll) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Already pulled up: moving down lowers the card before the text scrolls.
                if (!canChat || pull >= 0f || available.y <= 0f) return Offset.Zero
                val used = minOf(available.y, -pull)
                pullBy(used)
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!canChat || !dragged || available.y >= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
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
    val choice = card.choices.singleOrNull()
    val footer = choice != null || card.actions.isNotEmpty()
    // On a low screen a second row under the buttons would leave no room for the question itself.
    val asideScrolls = low && choice != null
    Column(
        Modifier.fillMaxWidth()
            .offset { IntOffset(0, (pull * 0.5f).toInt()) }
            // After the pull, so what measures the card sees it where it is drawn.
            .then(modifier)
            .then(
                if (glass) Modifier.glass(cornerRadius = 28.dp, tint = readingTint()).clip(GLASS_CARD)
                else Modifier.edgeLight(CARD).clip(CARD).background(sheetSurface())
            )
            .draggable(
                state = drag,
                orientation = Orientation.Vertical,
                enabled = card.canChat,
                onDragStopped = { velocity -> letGo(velocity) },
            )
            .semantics {
                isTraversalGroup = true
                if (card.canChat) customActions = listOf(CustomAccessibilityAction("Open in chat") { expand(); true })
            }
            .animateContentSize(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium), Alignment.BottomStart),
    ) {
        // The handle and the question open the chat together, so the target is big enough to hit.
        // The space stays the same without a handle: it comes and goes under the same words.
        Box(
            Modifier.fillMaxWidth()
                .then(if (card.canChat) Modifier.clickable(onClickLabel = "Open in chat", role = Role.Button) { expand() } else Modifier)
                .heightIn(min = if (card.heard.isBlank()) CARD_PADDING else CARD_TOP),
        ) {
            if (card.canChat) {
                Box(
                    Modifier.align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(FtwTheme.colors.primary.copy(alpha = 0.3f)),
                )
            }
            if (card.heard.isNotBlank()) Question(card.heard, Modifier.padding(start = CARD_PADDING, end = CARD_PADDING, top = CARD_PADDING, bottom = 6.dp))
        }
        Column(
            Modifier.weight(1f, fill = false)
                .fillMaxWidth()
                .nestedScroll(textPull)
                .scrollFade(scroll)
                .verticalScroll(scroll)
                .padding(horizontal = CARD_PADDING),
        ) {
            MarkdownText(
                markdown = card.text,
                color = FtwTheme.colors.primary,
                style = answerStyle(card.text),
                modifier = Modifier.fillMaxWidth().semantics { if (announce) liveRegion = LiveRegionMode.Polite },
            )
            if (!choice?.detail.isNullOrBlank()) Detail(choice.detail, Modifier.padding(top = 4.dp), style = searchLabelStyle())
            if (card.choices.size > 1) Choices(card.choices, onConfirm, onReject)
            if (asideScrolls) Actions(card.actions, ButtonLook.ASIDE, Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(if (card.choices.size > 1 || footer) 10.dp else 18.dp))
        }
        // Stay put while the words above them scroll.
        if (footer) {
            Column(
                Modifier.padding(start = CARD_PADDING, end = CARD_PADDING, top = 8.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (choice != null) Buttons {
                    CardButton(choice.label, ButtonLook.MAIN) { onConfirm(choice.id) }
                    CardButton("Cancel", ButtonLook.QUIET, onReject)
                }
                // Beside a question the actions are not its answer ("Turn on" phone access while
                // it asks about the dialer), so they never get the main button's look.
                if (card.leads && choice == null) Buttons {
                    card.actions.forEachIndexed { i, action -> CardButton(action.label, if (i == 0) ButtonLook.MAIN else ButtonLook.QUIET, action.run) }
                } else if (!asideScrolls) {
                    Actions(card.actions, if (choice != null) ButtonLook.ASIDE else ButtonLook.QUIET)
                }
            }
        }
    }
}

@Composable
private fun Actions(actions: List<CapsuleAction>, look: ButtonLook, modifier: Modifier = Modifier) {
    if (actions.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { CardButton(it.label, look, it.run) }
    }
}

/** The contacts or apps to pick from, each a row big enough to hit. */
@Composable
private fun Choices(choices: List<AssistantChoice>, onConfirm: (String) -> Unit, onReject: () -> Unit) {
    val row = RoundedCornerShape(16.dp)
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { choice ->
            Column(
                Modifier.fillMaxWidth()
                    .clip(row)
                    .background(raisedColor())
                    .clickable(role = Role.Button) { onConfirm(choice.id) }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                FtwText(choice.label, style = searchLabelStyle().copy(textDirection = TextDirection.Content), maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (choice.detail.isNotBlank()) Detail(choice.detail)
            }
        }
        FtwText(
            "None of these",
            style = searchLabelStyle(),
            color = subInk(),
            modifier = Modifier.fillMaxWidth()
                .clip(row)
                .clickable(role = Role.Button, onClick = onReject)
                .heightIn(min = 48.dp)
                .wrapContentHeight()
                .padding(horizontal = 16.dp),
        )
    }
}

/** "Mobile ··1234": which of someone's numbers. The dots are read as "ending". */
@Composable
private fun Detail(detail: String, modifier: Modifier = Modifier, style: TextStyle = subStyle()) = FtwText(
    detail,
    style = style,
    color = subInk(),
    modifier = modifier.semantics { contentDescription = detail.replace("··", "ending ") },
)

/**
 * The main button and the quiet ones beside it, the main one taking the room
 * to spare. When their words don't fit side by side they stack instead.
 */
@Composable
private fun Buttons(content: @Composable () -> Unit) = Layout(content, Modifier.fillMaxWidth()) { buttons, constraints ->
    val gap = 8.dp.roundToPx()
    val room = minOf(constraints.maxWidth, BUTTONS_WIDTH.roundToPx())
    val wanted = buttons.map { it.maxIntrinsicWidth(Constraints.Infinity) }
    val spare = room - wanted.sum() - gap * (buttons.size - 1)
    val placed = buttons.mapIndexed { i, button ->
        val width = if (spare < 0) room else wanted[i] + if (i == 0) spare else 0
        button.measure(Constraints(minWidth = width, maxWidth = width))
    }
    if (spare < 0) {
        layout(constraints.maxWidth, placed.sumOf { it.height } + gap * (placed.size - 1)) {
            var y = 0
            placed.forEach { it.placeRelative(0, y); y += it.height + gap }
        }
    } else {
        layout(constraints.maxWidth, placed.maxOf { it.height }) {
            var x = 0
            placed.forEach { it.placeRelative(x, 0); x += it.width + gap }
        }
    }
}

/** [ASIDE] is only an outline: something else to do, next to a question's own buttons. */
private enum class ButtonLook { MAIN, QUIET, ASIDE }

@Composable
private fun CardButton(text: String, look: ButtonLook, onClick: () -> Unit) {
    val glass = isGlass
    val ink = FtwTheme.colors.primary
    val main = look == ButtonLook.MAIN
    val press = remember { MutableInteractionSource() }
    Box(
        Modifier
            .then(if (glass) Modifier.glassPress(press, 1.03f) else Modifier)
            .clip(PILL)
            .then(
                when (look) {
                    ButtonLook.MAIN -> Modifier.background(ink)
                    ButtonLook.QUIET -> Modifier.background(raisedColor())
                    ButtonLook.ASIDE -> Modifier.border(1.dp, ink.copy(alpha = 0.24f), PILL)
                }
            )
            .clickable(press, if (glass) null else LocalIndication.current, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(
            text,
            style = if (main) searchLabelStyle().copy(fontWeight = FontWeight.SemiBold) else searchLabelStyle(),
            color = if (main) FtwTheme.colors.primaryInverse else ink.copy(alpha = 0.85f),
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Text fades out at an edge it can still scroll past: the sign that there is more. */
private fun Modifier.scrollFade(scroll: ScrollState, reversed: Boolean = false): Modifier = this
    .graphicsLayer {
        // A layer of its own only while there is something to fade.
        val scrolls = scroll.canScrollForward || scroll.canScrollBackward
        compositingStrategy = if (scrolls) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }
    .drawWithContent {
        drawContent()
        val moreAbove = if (reversed) scroll.canScrollForward else scroll.canScrollBackward
        val moreBelow = if (reversed) scroll.canScrollBackward else scroll.canScrollForward
        val edge = minOf(36.dp.toPx(), size.height / 3)
        if (moreAbove) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = edge),
                size = Size(size.width, edge),
                blendMode = BlendMode.DstIn,
            )
        }
        if (moreBelow) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - edge, endY = size.height),
                topLeft = Offset(0f, size.height - edge),
                size = Size(size.width, edge),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/**
 * The card growing from where it sat to the whole screen, in the page's own
 * colour, with its words kept in place, so the chat opening under it reads as
 * this card becoming the chat. An answer read to its end was [scrolled]; it
 * glides back to its first line instead of jumping there.
 */
@Composable
private fun ExpandingCard(from: Rect, card: BarCard?, scrolled: Int, onExpanded: () -> Unit) {
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        grow.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
        onExpanded()
    }
    val page = FtwTheme.colors.primaryInverse
    val density = LocalDensity.current
    val statusBar = WindowInsets.statusBars.getTop(density)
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
                    Modifier.padding(horizontal = CARD_PADDING)
                        .layout { measurable, constraints ->
                            // From where the card had its first line to under the chat's title.
                            val padTop = (lerp(CARD_PADDING, 72.dp, grow.value).toPx() + statusBar * grow.value).roundToInt()
                            val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                            layout(placeable.width, constraints.maxHeight) { placeable.place(0, padTop) }
                        }
                        .graphicsLayer { alpha = 1f - grow.value * 0.4f },
                ) {
                    if (card.heard.isNotBlank()) Question(card.heard, Modifier.heightIn(min = CARD_TOP - CARD_PADDING).padding(bottom = 6.dp))
                    Box(Modifier.clipToBounds()) {
                        MarkdownText(
                            card.text,
                            FtwTheme.colors.primary,
                            style = answerStyle(card.text),
                            modifier = Modifier.graphicsLayer { translationY = -scrolled * (1f - grow.value) },
                        )
                    }
                }
            }
        }
    }
}
