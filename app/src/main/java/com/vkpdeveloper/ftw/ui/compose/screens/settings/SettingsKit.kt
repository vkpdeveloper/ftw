package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.absoluteValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.glass.GlassScaffold
import com.vkpdeveloper.ftw.ui.compose.glass.LocalInGlassScaffold
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassDark
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSwitch
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.edgeLight
import com.vkpdeveloper.ftw.ui.compose.widgets.LocalInSheet
import java.util.Locale

/*
 * Building blocks for every settings page: a big title, small caps group
 * labels, and rounded cards of rows with the name on the left and the
 * value, switch or button on the right. Pages should be made only of these,
 * so the whole of Settings reads as one system.
 */

/**
 * Space a settings page leaves at its top and bottom. Inside home the
 * bottom clears the dock; on a standalone page it clears the system bars.
 */
val LocalSettingsInsets = staticCompositionLocalOf<PaddingValues?> { null }

@Composable
internal fun settingsInsets(): PaddingValues = LocalSettingsInsets.current ?: PaddingValues(
    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
)

/** Fill of cards and fields. Inside a sheet it matches the sheet's rows. */
@Composable
internal fun cardColor(): Color = if (LocalInSheet.current) dockSurface() else FtwTheme.colors.primary.copy(alpha = 0.07f)

/**
 * A card: its fill, with the light that runs once around the edge as it appears.
 * Glass draws no panel: the content sits on the dimmed wallpaper like the
 * rows around it, so a page is not a stack of boxes. A passed [shape] still
 * clips, for press feedback.
 */
@Composable
internal fun Modifier.cardSurface(shape: Shape? = null): Modifier {
    if (isGlass) return clip(shape ?: RoundedCornerShape(GlassCardCorner))
    val paperShape = shape ?: RoundedCornerShape(20.dp)
    return edgeLight(paperShape).clip(paperShape).background(cardColor())
}

/** Glass corners for press feedback and the few true surfaces left. */
internal val GlassCardCorner = 26.dp

/**
 * Glass pages put their rows straight on the wallpaper, so they need the
 * reading scrim. Standalone that is a reading [GlassScaffold]; inside home's
 * lighter scaffold one more layer brings it to about the same density.
 */
@Composable
internal fun GlassFrame(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (!LocalInGlassScaffold.current) GlassScaffold(modifier.fillMaxSize(), reading = true, content = content)
    else Box(modifier.fillMaxSize(), content = content)
}

/**
 * Glass: one scrim behind all of Settings, so it stays still while pages
 * slide. Paper passes [content] through.
 */
@Composable
internal fun SettingsBackdrop(content: @Composable () -> Unit) {
    when {
        !isGlass -> content()
        !LocalInGlassScaffold.current -> GlassScaffold(Modifier.fillMaxSize(), reading = true) { content() }
        else -> Box(Modifier.fillMaxSize().background(glassReadingLayer())) { content() }
    }
}

/** What home's light scrim needs on top to read like a reading scaffold. */
@Composable
internal fun glassReadingLayer(): Color = if (glassDark()) Color.Black.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.5f)

/**
 * Dim ink for secondary text. Glass rows have no card behind them, only the
 * dimmed wallpaper, so dim text keeps more ink there to stay readable.
 */
@Composable
internal fun dimInk(paper: Float, glass: Float = (paper + 0.25f).coerceAtMost(0.8f)): Color =
    FtwTheme.colors.primary.copy(alpha = if (isGlass) glass else paper)

/**
 * iOS-style scroll edges for Glass pages: content fades out under the
 * floating title and under the dock instead of showing through them.
 * Put it before the scroll modifier so it covers the viewport.
 */
internal fun Modifier.glassEdgeFade(topClear: Dp, bottomClear: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val h = size.height
        if (h <= 0f) return@drawWithContent
        val ramp = 22.dp.toPx()
        val top = topClear.toPx()
        val bottom = h - bottomClear.toPx()
        fun at(y: Float) = (y / h).coerceIn(0f, 1f)
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                at(top - ramp * 2) to Color.Transparent,
                at(top) to Color.Black,
                at(bottom - ramp) to Color.Black,
                at(bottom + ramp) to Color.Transparent,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/** Top padding that clears the floating glass title. */
private val GlassTitleClearance = 10.dp + 52.dp + 12.dp

/**
 * Press feedback for glass rows and buttons: a soft swell plus a little light
 * inside [shape]'s bounds. Pair it with `clickable(interactionSource = source, indication = null)`.
 */
internal fun Modifier.glassPressGlow(
    source: MutableInteractionSource,
    pressedScale: Float = 1.02f,
    corner: Dp = 18.dp,
): Modifier = composed {
    val pressed by source.collectIsPressedAsState()
    val glow by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
        label = "glassGlow",
    )
    val alpha = if (glassDark()) 0.10f else 0.45f
    glassPress(source, pressedScale).drawBehind {
        if (glow > 0f) {
            drawRoundRect(Color.White.copy(alpha = alpha * glow), cornerRadius = CornerRadius(corner.toPx()))
        }
    }
}

@Composable
internal fun raisedColor(): Color = FtwTheme.colors.primary.copy(alpha = 0.12f)

@Composable
internal fun dimColor(): Color = dimInk(0.5f, 0.75f)

/** Subtitles, group labels and notes: dim, but at least 4.5:1 on black and on glass. */
@Composable
internal fun subInk(): Color = dimInk(0.62f, 0.8f)

/** Destructive rows only: Delete, Disconnect. */
internal val DangerColor = Color(0xFFFF6B6B)

/** A value worth a second look, not an error: "Not your home app". */
@Composable
internal fun attentionColor(): Color = if (glassDark()) FtwInk.AMBER.bright else FtwInk.AMBER.deep

/** Row text: a step smaller than the launcher's body text. */
@Composable
internal fun rowStyle(): TextStyle = FtwTheme.typography.textSmall.let { it.copy(fontSize = it.fontSize * 0.88f) }

@Composable
internal fun subStyle(): TextStyle = FtwTheme.typography.textSmall.let { it.copy(fontSize = atLeast(it.fontSize * 0.72f, 12.sp)) }

@Composable
private fun labelStyle(): TextStyle = FtwTheme.typography.textSmallBold.let {
    val size = atLeast(it.fontSize * 0.64f, 11.sp)
    it.copy(fontSize = size, letterSpacing = size * 0.125f)
}

/** Small text never drops below [min], whatever the font's own size tuning. */
private fun atLeast(size: TextUnit, min: TextUnit): TextUnit = if (size.value < min.value) min else size

/** Big number for snapshot cards and amount sheets. */
@Composable
fun bigNumberStyle(): TextStyle = FtwTheme.typography.textLarge.copy(fontWeight = FtwTheme.typography.appName.fontWeight)

/**
 * A scrolling settings page. [onBack] adds the back arrow before the title;
 * the root page has none.
 */
@Composable
fun SettingsPage(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val insets = settingsInsets()
    if (isGlass) {
        GlassFrame {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .glassEdgeFade(insets.calculateTopPadding() + GlassTitleClearance, insets.calculateBottomPadding())
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(top = insets.calculateTopPadding() + GlassTitleClearance, bottom = insets.calculateBottomPadding() + 24.dp),
                content = content,
            )
            FloatingTitle(title, onBack, insets)
        }
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(top = insets.calculateTopPadding() + 34.dp, bottom = insets.calculateBottomPadding() + 24.dp),
    ) {
        PageTitle(title, onBack)
        Spacer(Modifier.height(14.dp))
        content()
    }
}

/**
 * [SettingsPage] for a page that lists every installed app: the same look,
 * but rows are only composed as they scroll in. Use [settingsCardItems] for
 * the long card and `item {}` for everything else.
 */
@Composable
fun LazySettingsPage(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    val insets = settingsInsets()
    if (isGlass) {
        GlassFrame {
            LazyColumn(
                modifier = modifier
                    .fillMaxSize()
                    .glassEdgeFade(insets.calculateTopPadding() + GlassTitleClearance, insets.calculateBottomPadding()),
                contentPadding = PaddingValues(
                    start = 18.dp,
                    end = 18.dp,
                    top = insets.calculateTopPadding() + GlassTitleClearance,
                    bottom = insets.calculateBottomPadding() + 24.dp,
                ),
                content = content,
            )
            FloatingTitle(title, onBack, insets)
        }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 18.dp,
            end = 18.dp,
            top = insets.calculateTopPadding() + 34.dp,
            bottom = insets.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item(key = "title") {
            Column {
                PageTitle(title, onBack)
                Spacer(Modifier.height(14.dp))
            }
        }
        content()
    }
}

/**
 * A [SettingsCard] whose rows are lazy items: each row paints its slice of the
 * card (fill, rounded ends, outline, the hairline above it), so the stack
 * looks like one card.
 */
internal fun <T> LazyListScope.settingsCardItems(
    items: List<T>,
    key: (T) -> Any,
    label: String? = null,
    // Fades the card in and out as it is added or dropped.
    animate: Boolean = false,
    row: @Composable (T) -> Unit,
) {
    item(key = "label:$label") {
        Box(if (animate) Modifier.animateItem() else Modifier) {
            if (label != null) GroupLabel(label, Modifier.rowLabelIndent()) else Spacer(Modifier.height(10.dp))
        }
    }
    itemsIndexed(items, key = { _, item -> key(item) }) { index, item ->
        CardSlice(
            first = index == 0,
            last = index == items.lastIndex,
            modifier = if (animate) Modifier.animateItem() else Modifier,
        ) { row(item) }
    }
}

@Composable
private fun CardSlice(first: Boolean, last: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val glass = isGlass
    val corner = if (glass) GlassCardCorner else 20.dp
    val shape = when {
        first && last -> RoundedCornerShape(corner)
        first -> RoundedCornerShape(topStart = corner, topEnd = corner)
        last -> RoundedCornerShape(bottomStart = corner, bottomEnd = corner)
        else -> RectangleShape
    }
    val ink = FtwTheme.colors.primary
    val divider = dividerColor()
    val card = RoundedCornerShape(corner)
    if (glass) {
        // Glass: plain rows on the wallpaper, a hairline between each pair.
        Box(
            modifier = modifier
                .fillMaxWidth()
                .drawWithContent {
                    drawContent()
                    if (!first) drawLine(divider, Offset(18.dp.toPx(), 0f), Offset(size.width, 0f), 1.dp.toPx())
                }
                .clip(shape),
        ) { content() }
        return
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            // Drawn outside the clip, like [cardSurface]'s outline and [SettingsCard]'s lines.
            .drawWithContent {
                drawContent()
                val stroke = 1.dp.toPx()
                if (!first) drawLine(divider, Offset(18.dp.toPx(), 0f), Offset(size.width, 0f), stroke)
                // The whole card's outline, stretched past this row's open ends and cut to it.
                val reach = corner.toPx() * 4
                val top = if (first) 0f else -reach
                val bottom = if (last) size.height else size.height + reach
                clipRect(
                    left = -stroke,
                    top = if (first) -stroke else 0f,
                    right = size.width + stroke,
                    bottom = if (last) size.height + stroke else size.height,
                ) {
                    translate(top = top) {
                        val outline = card.createOutline(Size(size.width, bottom - top), layoutDirection, this)
                        drawOutline(outline, ink.copy(alpha = ink.alpha * 0.12f), style = Stroke(stroke))
                    }
                }
            }
            .clip(shape)
            .background(cardColor()),
    ) { content() }
}

@Composable
fun PageTitle(title: String, onBack: (() -> Unit)?) {
    if (isGlass) {
        GlassTitle(title, onBack)
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (onBack != null) Modifier.clickable(onClickLabel = "Back", role = Role.Button, onClick = onBack)
                else Modifier,
            )
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        if (onBack != null) {
            FtwText(text = "‹", style = FtwTheme.typography.textLarge, color = dimColor())
            Spacer(Modifier.width(12.dp))
        }
        FtwText(text = title, style = FtwTheme.typography.textLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The page title floating over a Glass page, clear of the status bar. */
@Composable
private fun BoxScope.FloatingTitle(title: String, onBack: (() -> Unit)?, insets: PaddingValues) {
    Box(
        Modifier
            .align(Alignment.TopStart)
            .padding(start = 14.dp, end = 14.dp, top = insets.calculateTopPadding() + 10.dp),
    ) { GlassTitle(title, onBack) }
}

/** A glass capsule holding the back arrow and title; the whole capsule is the back button. */
@Composable
private fun GlassTitle(title: String, onBack: (() -> Unit)?) {
    val source = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .then(if (onBack != null) Modifier.glassPress(source) else Modifier)
            .height(52.dp)
            .glass(cornerRadius = 26.dp)
            .clip(CircleShape)
            .then(
                if (onBack != null) {
                    Modifier.clickable(
                        interactionSource = source,
                        indication = null,
                        onClickLabel = "Back",
                        role = Role.Button,
                        onClick = onBack,
                    )
                } else Modifier,
            )
            .padding(start = if (onBack != null) 16.dp else 22.dp, end = 22.dp),
    ) {
        if (onBack != null) {
            FtwText(text = "‹", style = FtwTheme.typography.textMedium, color = dimColor())
            Spacer(Modifier.width(10.dp))
        }
        FtwText(text = title, style = FtwTheme.typography.textMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Small caps label above a card. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    FtwText(
        text = text.uppercase(),
        style = labelStyle(),
        color = subInk(),
        modifier = modifier.padding(start = 6.dp, top = 20.dp, bottom = 8.dp),
    )
}

/**
 * A rounded card of rows with a hairline between each pair. Rows that
 * collapse to zero height (hidden by an AnimatedVisibility) get no line, so
 * cards can hold conditional rows.
 */
@Composable
fun SettingsCard(
    modifier: Modifier = Modifier,
    label: String? = null,
    content: @Composable () -> Unit,
) {
    if (label != null) GroupLabel(label, Modifier.rowLabelIndent()) else Spacer(Modifier.height(10.dp))
    val divider = dividerColor()
    // Written during layout and read while drawing the same frame, so it
    // needs no state: any change to the rows re-runs both.
    val lines = remember { DividerPositions() }
    Layout(
        content = content,
        modifier = modifier
            .fillMaxWidth()
            .cardSurface()
            .drawWithContent {
                drawContent()
                val stroke = 1.dp.toPx()
                lines.ys.forEach { y ->
                    drawLine(divider, Offset(18.dp.toPx(), y), Offset(size.width, y), stroke)
                }
            },
    ) { measurables, constraints ->
        val rows = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = rows.sumOf { it.height }
        layout(constraints.maxWidth, height) {
            val ys = ArrayList<Float>(rows.size)
            var y = 0
            var seenVisible = false
            rows.forEach { row ->
                if (row.height > 0) {
                    if (seenVisible) ys += y.toFloat()
                    seenVisible = true
                }
                row.placeRelative(0, y)
                y += row.height
            }
            lines.ys = ys
        }
    }
}

/** Glass rows have no card edge, so a label or note beside them lines up with their text. */
@Composable
private fun Modifier.rowLabelIndent(): Modifier = if (isGlass) padding(start = 12.dp) else this

/** Hairline between rows. Glass has no card fill to separate them, so it is a little stronger. */
@Composable
internal fun dividerColor(): Color = dimInk(0.07f, 0.14f)

private class DividerPositions {
    var ys: List<Float> = emptyList()
}

/**
 * The base row. [trailing] sits at the end (value, switch or button). Rows
 * are at least 54dp tall so every one is an easy tap.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleColor: Color = FtwTheme.colors.primary,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    /** Glass only: lets the trailing control (a switch) react to the row's press. */
    interactionSource: MutableInteractionSource? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val glass = isGlass
    val source = interactionSource ?: remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .then(
                if (onClick != null || onLongClick != null) {
                    if (glass) {
                        Modifier
                            .glassPressGlow(source)
                            .combinedClickable(
                                interactionSource = source,
                                indication = null,
                                onClick = { onClick?.invoke() },
                                onLongClick = onLongClick,
                            )
                    } else {
                        Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick)
                    }
                } else Modifier,
            )
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            FtwText(text = title, style = rowStyle(), color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                FtwText(text = subtitle, style = subStyle(), color = subInk())
            }
        }
        trailing()
    }
}

/** Dim value on the right; amounts blur in privacy mode. */
@Composable
fun RowScope.TrailingValue(value: String, amount: Boolean = false, strong: Boolean = false, color: Color? = null) {
    val privacyOn by LocalPrivacyMode.current
    FtwText(
        text = value,
        style = if (strong) rowStyle().copy(fontWeight = FtwTheme.typography.textSmallBold.fontWeight) else rowStyle(),
        color = color ?: if (strong) FtwTheme.colors.primary else dimColor(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End,
        modifier = Modifier
            .padding(start = 12.dp)
            .widthIn(max = 190.dp)
            .privacyBlur(amount && privacyOn),
    )
}

@Composable
internal fun Chevron() {
    FtwText(
        text = "›",
        style = FtwTheme.typography.textMedium,
        color = dimInk(0.3f, 0.55f),
        modifier = Modifier.padding(start = 8.dp),
    )
}

/** Opens another page. */
@Composable
fun NavRow(title: String, value: String? = null, subtitle: String? = null, valueColor: Color? = null, onClick: () -> Unit) {
    SettingsItem(title = title, subtitle = subtitle, onClick = onClick) {
        if (value != null) TrailingValue(value, color = valueColor)
        Chevron()
    }
}

/** A name and its value. Tappable when [onClick] is set (usually to edit). */
@Composable
fun ValueRow(
    title: String,
    value: String,
    subtitle: String? = null,
    amount: Boolean = false,
    strong: Boolean = false,
    // Before onClick so a trailing lambda is the tap.
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    SettingsItem(title = title, subtitle = subtitle, onClick = onClick, onLongClick = onLongClick) {
        TrailingValue(value, amount = amount, strong = strong)
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onCheckedChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    SettingsItem(
        title = title,
        modifier = Modifier.switchSemantics(checked),
        subtitle = subtitle,
        onClick = { onCheckedChange(!checked) },
        interactionSource = source,
    ) {
        Spacer(Modifier.width(12.dp))
        FtwSwitch(checked = checked, onCheckedChange = null, interactionSource = source)
    }
}

/** For a row that owns its switch's tap: TalkBack reads "switch, on" or "off". */
internal fun Modifier.switchSemantics(checked: Boolean): Modifier = semantics {
    role = Role.Switch
    toggleableState = ToggleableState(checked)
}

/** A row with a small button on the right ("Turn on", "Run", "Pick"). */
@Composable
fun ActionRow(title: String, action: String, subtitle: String? = null, onClick: () -> Unit) {
    SettingsItem(title = title, subtitle = subtitle, onClick = onClick) {
        Spacer(Modifier.width(12.dp))
        PillButton(action, onClick = onClick)
    }
}

/** A dim row that adds something to the card above it ("Add payment"). */
@Composable
fun AddRow(title: String, onClick: () -> Unit) {
    SettingsItem(title = title, titleColor = dimColor(), onClick = onClick)
}

@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (isGlass) {
        val source = remember { MutableInteractionSource() }
        FtwText(
            text = text,
            style = subStyle().copy(fontSize = subStyle().fontSize * 1.05f),
            maxLines = 1,
            modifier = modifier
                .glassPressGlow(source, pressedScale = 1.08f, corner = 50.dp)
                .glass(cornerRadius = 50.dp)
                .clip(CircleShape)
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
                .padding(horizontal = 15.dp, vertical = 8.dp),
        )
        return
    }
    FtwText(
        text = text,
        style = subStyle().copy(fontSize = subStyle().fontSize * 1.05f),
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(raisedColor())
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/** Full-width solid button, for the one main action on a page or sheet. */
@Composable
fun SolidButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val bg by animateColorAsState(if (enabled) FtwTheme.colors.primary else raisedColor(), label = "solidBg")
    val fg by animateColorAsState(
        if (enabled) FtwTheme.colors.primaryInverse else FtwTheme.colors.primary.copy(alpha = 0.35f),
        label = "solidFg",
    )
    if (isGlass) {
        val source = remember { MutableInteractionSource() }
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(52.dp)
                .glassPress(source, 1.04f)
                .clip(CircleShape)
                .background(bg)
                .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            FtwText(text = text, style = FtwTheme.typography.textSmallBold, color = fg)
        }
        return
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(text = text, style = FtwTheme.typography.textSmallBold, color = fg)
    }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (isGlass) {
        val source = remember { MutableInteractionSource() }
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(52.dp)
                .glassPressGlow(source, pressedScale = 1.04f, corner = 50.dp)
                .glass(cornerRadius = 50.dp)
                .clip(CircleShape)
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            FtwText(text = text, style = FtwTheme.typography.textSmallBold)
        }
        return
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(CircleShape)
            .background(raisedColor())
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(text = text, style = FtwTheme.typography.textSmallBold)
    }
}

/** A row with a thin bar under it, for shares of a total. */
@Composable
fun BarRow(title: String, value: String, fraction: Float, onClick: (() -> Unit)? = null) {
    val track = dimInk(0.1f, 0.22f)
    val fill = FtwTheme.colors.primary.copy(alpha = 0.75f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FtwText(text = title, style = rowStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TrailingValue(value, amount = true, strong = true)
        }
        Spacer(Modifier.height(8.dp))
        ProgressBar(fraction, track = track, fill = fill, height = 3.dp)
    }
}

@Composable
fun ProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    track: Color = dimInk(0.14f, 0.24f),
    fill: Color = FtwTheme.colors.primary,
    height: Dp = 8.dp,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(track),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .clip(CircleShape)
                .background(fill),
        )
    }
}

/**
 * A choice that opens in place: the row shows the current option, tapping
 * it lists every option under it with a tick on the chosen one.
 */
@Composable
fun ChoiceRow(
    title: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    subtitle: String? = null,
    /** Restyles one option, e.g. a font name drawn in that font. */
    optionStyle: (@Composable (Int) -> TextStyle)? = null,
) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Column {
        SettingsItem(title = title, subtitle = subtitle, onClick = { open = !open }) {
            FtwText(
                text = options.getOrNull(selected) ?: "",
                style = rowStyle(),
                color = if (open) FtwTheme.colors.primary else dimColor(),
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp),
            )
            Chevron()
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(160, delayMillis = 60)),
            exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(100)),
        ) {
            Column(modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                options.forEachIndexed { index, option ->
                    OptionLine(option, index == selected, style = optionStyle?.invoke(index)) {
                        onSelect(index)
                        open = false
                    }
                }
            }
        }
    }
}

@Composable
fun OptionLine(text: String, selected: Boolean, style: TextStyle? = null, sub: String? = null, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) raisedColor() else Color.Transparent, label = "optionBg")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = if (sub != null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            FtwText(text = text, style = style ?: rowStyle(), color = style?.color?.takeIf { it != Color.Unspecified } ?: FtwTheme.colors.primary)
            if (sub != null) FtwText(text = sub, style = subStyle(), color = dimColor())
        }
        if (selected) FtwText(text = "✓", style = rowStyle())
    }
}

/** Two to four options side by side, one selected. */
@Composable
fun Segmented(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    if (isGlass) {
        GlassSegmented(options, selected, modifier, onSelect)
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(cardColor())
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, option ->
            val bg by animateColorAsState(if (index == selected) raisedColor() else Color.Transparent, label = "segBg")
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(bg)
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(
                    text = option,
                    style = subStyle().copy(fontSize = subStyle().fontSize * 1.1f),
                    color = if (index == selected) FtwTheme.colors.primary else dimColor(),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Glass [Segmented]: a glass capsule whose chosen option sits in a lighter
 * lens pill. The pill slides to a new option on a spring and stretches a
 * little while it travels, like iOS tab bars.
 */
@Composable
private fun GlassSegmented(options: List<String>, selected: Int, modifier: Modifier, onSelect: (Int) -> Unit) {
    val dark = glassDark()
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .glass(cornerRadius = 50.dp)
            .padding(4.dp),
    ) {
        val itemWidth = maxWidth / options.size.coerceAtLeast(1)
        val target = itemWidth * selected.coerceAtLeast(0)
        val x by animateDpAsState(
            targetValue = target,
            animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
            label = "lensX",
        )
        // 0 at rest, up to 1 a full option away from where it is heading.
        val travel = ((x - target).value.absoluteValue / itemWidth.value.coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (selected >= 0) {
            Box(
                Modifier
                    .matchParentSize()
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .offset(x = x)
                    .width(itemWidth)
                    .graphicsLayer {
                        scaleX = 1f + 0.16f * travel
                        scaleY = 1f - 0.06f * travel
                    }
                    .glass(
                        cornerRadius = 50.dp,
                        tint = Color.White.copy(alpha = if (dark) 0.16f else 0.55f),
                    ),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, option ->
                val source = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .glassPress(source, 1.05f)
                        .clip(CircleShape)
                        .clickable(interactionSource = source, indication = null, role = Role.Tab) { onSelect(index) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FtwText(
                        text = option,
                        style = subStyle().copy(fontSize = subStyle().fontSize * 1.1f),
                        color = if (index == selected) FtwTheme.colors.primary else dimColor(),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Dim explanatory line inside a page, used sparingly. */
@Composable
fun SettingsNote(text: String, modifier: Modifier = Modifier) {
    FtwText(
        text = text,
        style = subStyle(),
        color = subInk(),
        modifier = modifier.rowLabelIndent().padding(horizontal = 6.dp, vertical = 10.dp),
    )
}

@Deprecated("Use FtwSheet", ReplaceWith("FtwSheet(onDismiss, title, content)", "com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet"))
@Composable
fun FtwBottomSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) = FtwSheet(onDismiss = onDismiss, title = title, content = content)

/**
 * The app's one chip: a pill, filled white when [selected]. Used for every
 * choice or quick action laid out as chips, so they all look the same.
 */
@Composable
fun FtwChip(
    text: String,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    dim: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    FtwText(
        text = text,
        style = if (selected) rowStyle().copy(fontWeight = FontWeight.SemiBold) else rowStyle(),
        color = when {
            selected -> FtwTheme.colors.primaryInverse
            dim -> FtwTheme.colors.primary.copy(alpha = 0.55f)
            else -> FtwTheme.colors.primary.copy(alpha = 0.85f)
        },
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(if (selected) FtwTheme.colors.primary else raisedColor())
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 9.dp),
    )
}

@Deprecated(
    "Use the sheet action in widgets",
    ReplaceWith("SheetAction(label = text, onClick = onClick)", "com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction"),
)
@Composable
fun SheetAction(text: String, onClick: () -> Unit) =
    com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction(label = text, onClick = onClick)

/**
 * Sheet for typing one value: a big centred field, Cancel and Save.
 * [number] switches to the number pad and centres the value like an amount.
 */
@Composable
fun EditValueSheet(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    number: Boolean = false,
    prefix: String = "",
    hint: String = "",
    note: String? = null,
    saveLabel: String = "Save",
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    FtwSheet(onDismiss = onDismiss, title = title) {
        val style = if (number) {
            bigNumberStyle().copy(color = FtwTheme.colors.primary)
        } else {
            FtwTheme.typography.textMedium.copy(color = FtwTheme.colors.primary)
        }
        val field: @Composable (Modifier) -> Unit = { fieldModifier ->
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
                modifier = fieldModifier.focusRequester(focus),
                decorationBox = { inner ->
                    Box {
                        if (value.text.isEmpty() && hint.isNotEmpty()) FtwText(text = hint, style = style, color = dimColor())
                        inner()
                    }
                },
            )
        }
        if (number) {
            // Prefix and digits stay centred together as the amount grows.
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (prefix.isNotEmpty()) FtwText(text = prefix, style = style, color = FtwTheme.colors.primary, modifier = Modifier.padding(end = 4.dp))
                field(Modifier.width(IntrinsicSize.Min).widthIn(min = 24.dp))
            }
        } else {
            field(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(cardColor())
                    .padding(16.dp),
            )
        }
        if (note != null) {
            FtwText(
                text = note,
                style = subStyle(),
                color = dimColor(),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        extra?.invoke(this)
        Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton("Cancel", modifier = Modifier.weight(1f), onClick = onDismiss)
            SolidButton(saveLabel, modifier = Modifier.weight(1f)) { onSave(value.text.trim()) }
        }
    }
}

/**
 * A time typed as hour and minute, "HH:mm" in and out. Follows the phone's
 * 12 or 24 hour setting; in 12 hour time an am/pm choice sits under it.
 * [onChange] only fires for a real time, so a half-typed hour keeps the last one.
 */
@Composable
fun TimeInput(time: String, onChange: (String) -> Unit) {
    val context = LocalContext.current
    val is24 = remember { DateFormat.is24HourFormat(context) }
    val (startHour, startMinute) = remember { time.split(":").map(String::toInt) }
    var hour by remember {
        val shown = if (is24) startHour else (startHour + 11) % 12 + 1
        mutableStateOf(TextFieldValue(shown.toString().padStart(2, '0')))
    }
    var minute by remember { mutableStateOf(TextFieldValue(startMinute.toString().padStart(2, '0'))) }
    var pm by remember { mutableStateOf(startHour >= 12) }
    fun emit() {
        val h = hour.text.toIntOrNull() ?: return
        val m = minute.text.toIntOrNull()?.takeIf { it in 0..59 } ?: return
        val h24 = when {
            is24 -> h.takeIf { it in 0..23 }
            h in 1..12 -> h % 12 + if (pm) 12 else 0
            else -> null
        } ?: return
        onChange("%02d:%02d".format(Locale.US, h24, m))
    }
    val style = bigNumberStyle().copy(color = FtwTheme.colors.primary, textAlign = TextAlign.Center)
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimeField(hour, style, "Hour") {
                hour = it
                emit()
            }
            FtwText(text = ":", style = style, modifier = Modifier.padding(horizontal = 10.dp))
            TimeField(minute, style, "Minute") {
                minute = it
                emit()
            }
        }
        if (!is24) {
            Segmented(listOf("am", "pm"), if (pm) 1 else 0) {
                pm = it == 1
                emit()
            }
        }
    }
}

/**
 * Two digits. A digit typed into a full field starts it again, so typing
 * replaces the time wherever the cursor sits. Only the focused field shows
 * a selection.
 */
@Composable
private fun TimeField(value: TextFieldValue, style: TextStyle, label: String, onValueChange: (TextFieldValue) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    androidx.compose.foundation.text.BasicTextField(
        value = if (focused) value else value.copy(selection = TextRange(value.text.length)),
        onValueChange = { typed ->
            val digits = typed.text.filter(Char::isDigit)
            onValueChange(
                if (digits.length <= 2) {
                    typed.copy(text = digits)
                } else {
                    val last = typed.text.getOrNull(typed.selection.start - 1)?.takeIf(Char::isDigit)?.toString() ?: digits.take(2)
                    TextFieldValue(last, TextRange(last.length))
                },
            )
        },
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(FtwTheme.colors.primary),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier
            .width(IntrinsicSize.Min)
            .widthIn(min = 88.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(cardColor())
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label },
    )
}

/** A labelled text field for sheets that ask for more than one value. */
@Composable
fun SheetField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    number: Boolean = false,
) {
    val style = FtwTheme.typography.textMedium.copy(color = FtwTheme.colors.primary)
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(FtwTheme.colors.primary),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(cardColor())
            .padding(16.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) FtwText(text = hint, style = style, color = dimColor())
                inner()
            }
        },
    )
}
