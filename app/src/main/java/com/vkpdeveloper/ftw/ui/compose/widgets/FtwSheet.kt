package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.home.isDarkInk
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/*
 * The app's one bottom sheet, as the long-press app sheet draws it: attached
 * to the bottom edge with 28dp top corners, a step up from the background, a
 * handle, a big title and 8dp between rows.
 *
 * - [FtwSheet] opens in its own window, so it works from any screen. Show it
 *   with `if (open) FtwSheet(...)`.
 * - [FtwSheetInPlace] is the same sheet drawn in place, for a host that keeps
 *   it inside its own AnimatedContent (home's overlays), so it can still
 *   slide away after the host drops it.
 *
 * Inside: [SheetAction] rows, [SheetText] lines and PopupButtons or
 * SolidButton. Settings cards and fields placed in a sheet switch to the
 * sheet's row fill by themselves.
 */

/** Surface of sheets and pop-up cards: a step up from the black or white background. */
@Composable
internal fun sheetSurface(): Color = if (isDarkInk()) Color(0xFF141414) else Color(0xFFF3F3F3)

/** True inside a sheet, where cards and fields use [dockSurface] like the sheet's rows. */
internal val LocalInSheet = staticCompositionLocalOf { false }

/**
 * The sheet in its own window. Dragging it down, tapping the scrim or back
 * slides it away and then calls [onDismiss]. Tall content scrolls.
 */
private val SHEET_SHAPE = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

@Composable
fun FtwSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    SheetWindow(onDismiss) { maxHeight ->
        SheetPanel(
            title = title,
            titleMaxLines = 2,
            titleIcon = null,
            scrollable = true,
            modifier = Modifier.heightIn(max = maxHeight),
            content = content,
        )
    }
}

/**
 * [FtwSheet] for a long list, such as every installed app: the same panel, but
 * rows are only composed as they scroll in. Put each row in an `item`.
 */
@Composable
fun FtwLazySheet(
    onDismiss: () -> Unit,
    title: String? = null,
    content: LazyListScope.() -> Unit,
) {
    SheetWindow(onDismiss) { maxHeight ->
        CompositionLocalProvider(LocalInSheet provides true) {
            LazyColumn(
                modifier = Modifier
                    .heightIn(max = maxHeight)
                    .fillMaxWidth()
                    .edgeLight(SHEET_SHAPE)
                    .clip(SHEET_SHAPE)
                    .background(sheetSurface())
                    .navigationBarsPadding()
                    .imePadding(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "handle") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SheetHandle() }
                }
                if (title != null) item(key = "title") { SheetTitle(title, titleMaxLines = 2, titleIcon = null) }
                content()
            }
        }
    }
}

/** The window, drag and scrim every windowed sheet shares; [panel] gets the height it may use. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetWindow(onDismiss: () -> Unit, panel: @Composable (maxHeight: Dp) -> Unit) {
    // Read before the sheet opens its own window, which would show the bar.
    val hostView = LocalView.current
    val statusBarHidden = remember {
        ViewCompat.getRootWindowInsets(hostView)?.isVisible(WindowInsetsCompat.Type.statusBars()) == false
    }
    // Material's sheet is only the window, the drag and the scrim here; the
    // panel inside is what shows.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        scrimColor = FtwTheme.colors.dialogShade,
        shape = RectangleShape,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        if (statusBarHidden) HideStatusBarInDialog()
        // The sheet is its own window, so toasts from inside it need their own host.
        ToastHost()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            panel(maxHeight - top - TOP_GAP)
        }
    }
}

/**
 * The sheet drawn in place, inside the host's AnimatedContent so the scrim
 * fades while the panel slides up from the bottom edge. The host must give
 * it the whole screen. Dragging anywhere pulls the panel down; let go past
 * [DISMISS_DRAG] or with a downward flick and it closes.
 */
@Composable
fun AnimatedVisibilityScope.FtwSheetInPlace(
    title: String,
    onDismiss: () -> Unit,
    titleMaxLines: Int = 1,
    titleIcon: ImageBitmap? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    val density = LocalDensity.current
    val dismissDragPx = with(density) { DISMISS_DRAG.toPx() }
    val dismissVelocityPx = with(density) { DISMISS_VELOCITY.toPx() }
    val dragState = rememberDraggableState { delta ->
        scope.launch { dragOffset.snapTo((dragOffset.value + delta).coerceAtLeast(0f)) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStopped = { velocity ->
                    if (dragOffset.value > dismissDragPx || velocity > dismissVelocityPx) onDismiss()
                    else dragOffset.animateTo(0f)
                },
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .animateEnterExit(enter = fadeIn(tween(200)), exit = fadeOut(tween(200)))
                .background(FtwTheme.colors.dialogShade)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        SheetPanel(
            title = title,
            titleMaxLines = titleMaxLines,
            titleIcon = titleIcon,
            scrollable = false,
            modifier = Modifier
                .animateEnterExit(
                    enter = slideInVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) { it },
                    exit = slideOutVertically(tween(220)) { it },
                )
                .offset { IntOffset(0, dragOffset.value.roundToInt()) }
                // Swallow taps so they don't reach the scrim and dismiss.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            content = content,
        )
    }
}

/** One full-width action in a sheet: an optional icon, then its label. */
@Composable
fun SheetAction(label: String, onClick: () -> Unit, @DrawableRes icon: Int? = null, detail: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(dockSurface())
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = FtwTheme.colors.primary.copy(alpha = 0.8f),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(14.dp))
        }
        FtwText(text = label, style = FtwTheme.typography.textSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail != null) {
            Spacer(Modifier.width(12.dp))
            FtwText(
                text = detail,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primary.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** A sentence or two in a sheet, under its title. */
@Composable
fun SheetText(text: String, modifier: Modifier = Modifier) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall,
        color = FtwTheme.colors.primary.copy(alpha = 0.7f),
        modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
}

@Composable
private fun SheetPanel(
    title: String?,
    titleMaxLines: Int,
    titleIcon: ImageBitmap?,
    scrollable: Boolean,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalInSheet provides true) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .edgeLight(SHEET_SHAPE)
                .clip(SHEET_SHAPE)
                .background(sheetSurface())
                .navigationBarsPadding()
                .imePadding()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SheetHandle(Modifier.align(Alignment.CenterHorizontally))
            if (title != null) SheetTitle(title, titleMaxLines, titleIcon)
            content()
        }
    }
}

@Composable
private fun SheetHandle(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(width = 36.dp, height = 4.dp)
            .clip(CircleShape)
            .background(FtwTheme.colors.primary.copy(alpha = 0.25f)),
    )
}

@Composable
private fun SheetTitle(title: String, titleMaxLines: Int, titleIcon: ImageBitmap?) {
    Row(
        modifier = Modifier.padding(top = 12.dp, bottom = 8.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (titleIcon != null) {
            Image(
                bitmap = titleIcon,
                contentDescription = null,
                modifier = Modifier.size(SHEET_TITLE_ICON_SIZE),
            )
            Spacer(Modifier.width(14.dp))
        }
        FtwText(
            text = title,
            style = FtwTheme.typography.textLarge,
            maxLines = titleMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The windowed sheet is its own window, and a new window shows the status
 * bar again. Hide it there too so home doesn't jump down while a sheet is open.
 */
@Composable
private fun HideStatusBarInDialog() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = generateSequence(view.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>()
            .firstOrNull()
            ?.window
        if (window != null) {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.statusBars())
            }
        }
        onDispose {}
    }
}

/** Size of the icon beside a sheet's title. */
val SHEET_TITLE_ICON_SIZE = 32.dp

// Space a tall windowed sheet leaves above itself, so it still reads as a sheet.
private val TOP_GAP = 32.dp
private val DISMISS_DRAG = 96.dp
private val DISMISS_VELOCITY = 900.dp
