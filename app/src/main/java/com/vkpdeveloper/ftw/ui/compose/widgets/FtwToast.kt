package com.vkpdeveloper.ftw.ui.compose.widgets

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.vkpdeveloper.ftw.ui.compose.gesture.SwipeAway
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import kotlinx.coroutines.delay
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.scaleIn
import androidx.compose.ui.graphics.TransformOrigin
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import kotlinx.coroutines.flow.MutableStateFlow

/** "Saved to **Food**  Undo": [text] in grey, then [bold] in white, then the action. */
data class ToastMessage(
    val text: String,
    val bold: String = "",
    val action: String? = null,
    val long: Boolean = false,
    val onAction: () -> Unit = {},
    val id: Long = System.nanoTime(),
)

/**
 * The app's toast: a dark pill at the bottom of the screen, drawn by the
 * top-most [ToastHost] on screen. With no host showing (the app is closed) it
 * falls back to the system toast.
 */
object FtwToast {
    internal val current = MutableStateFlow<ToastMessage?>(null)

    /** Hosts on screen, oldest first; the last one draws. */
    internal val hosts = mutableStateListOf<Host>()

    internal class Host(val aboveDock: Boolean?)

    fun show(context: Context, message: ToastMessage) {
        if (hosts.isNotEmpty()) {
            current.value = message
            return
        }
        val app = context.applicationContext
        val length = if (message.long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        Handler(Looper.getMainLooper()).post { Toast.makeText(app, message.text + message.bold, length).show() }
    }

    fun dismiss() {
        current.value = null
    }
}

/**
 * Centres the toast pill [gap] px above the lowest spot a popup can reach in its [host] window:
 * Android keeps popups off the navigation bar and keyboard, so that is [floor] px up from the
 * window's bottom edge. While the pill slides, the popup also holds [track] px below it.
 */
private class BottomOfWindow(private val host: View) : PopupPositionProvider {
    var floor by mutableIntStateOf(0)
    var gap by mutableIntStateOf(0)

    /** Set while measuring the popup, so it always matches the size passed in below. */
    var track = 0

    /** Glass only: room above the pill while it springs, so the overshoot isn't clipped. */
    var headroom = 0

    // Not windowSize: hosts drawn edge to edge with no layout limits report a huge one.
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val root = host.rootView
        return IntOffset(
            (root.width - popupContentSize.width) / 2,
            root.height - floor - gap - popupContentSize.height + track,
        )
    }
}

/**
 * Draws toasts for one window: the activity, a sheet, or the spend overlay.
 * Toasts float in their own small window, so they sit above the host's content.
 * [aboveDock] lifts the toast clear of the home dock (search bar) instead of covering it.
 * null follows the windows below: the spend overlay lifts only while home is under it.
 */
@Composable
fun ToastHost(aboveDock: Boolean? = false) {
    val token = remember { FtwToast.Host(aboveDock) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val onScreen = state.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(onScreen) {
        if (onScreen) FtwToast.hosts.add(token)
        onDispose { FtwToast.hosts.remove(token) }
    }
    val message by FtwToast.current.collectAsState()
    val accessibility = LocalAccessibilityManager.current
    val mine = FtwToast.hosts.lastOrNull() === token
    var shown by remember { mutableStateOf<ToastMessage?>(null) }
    val visible = remember { MutableTransitionState(false) }
    if (mine && message != null) shown = message
    visible.targetState = mine && message != null

    LaunchedEffect(message?.id) {
        val showing = message ?: return@LaunchedEffect
        val base = if (showing.action != null) 6000L else if (showing.long) 4000L else 2500L
        // The phone's "Time to take action" setting, and TalkBack, can ask for longer.
        delay(
            accessibility?.calculateRecommendedTimeoutMillis(
                base,
                containsIcons = false,
                containsText = true,
                containsControls = showing.action != null,
            ) ?: base
        )
        if (FtwToast.current.value?.id == showing.id) FtwToast.dismiss()
    }

    val toast = shown ?: return
    if (!visible.currentState && !visible.targetState) return
    val density = LocalDensity.current
    val lift = if (aboveDock ?: FtwToast.hosts.any { it.aboveDock == true }) DOCK_BOTTOM_MARGIN + DOCK_HEIGHT + 10.dp else 12.dp
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val floor = maxOf(navBottom, WindowInsets.ime.getBottom(density))
    val gap = with(density) { (navBottom.toDp() + lift).roundToPx() }
    val view = LocalView.current
    val position = remember(view) { BottomOfWindow(view) }
    SideEffect {
        position.floor = floor
        position.gap = gap
    }
    // A window takes every touch inside it, so at rest the popup is only as big as the pill,
    // and only a resting pill takes touches (a swipe, or its action). The rest reaches the screen below.
    val resting = visible.isIdle && visible.currentState
    val glass = isGlass
    val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        if (resting) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    Popup(popupPositionProvider = position, properties = PopupProperties(flags = flags)) {
        Layout(
            content = {
                AnimatedVisibility(
                    visibleState = visible,
                    // Glass: rises from below the screen edge on a spring and settles, like an iOS banner.
                    enter = if (glass) {
                        fadeIn(tween(140)) +
                            slideInVertically(spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow)) { it + position.gap } +
                            scaleIn(spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.86f, transformOrigin = TransformOrigin(0.5f, 1f))
                    } else {
                        fadeIn(tween(180)) + slideInVertically(tween(220)) { (it + position.gap) / 3 }
                    },
                    exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { (it + position.gap) / 3 },
                ) {
                    SwipeAway(
                        key = toast.id,
                        onDismiss = { if (FtwToast.current.value?.id == toast.id) FtwToast.dismiss() },
                    ) {
                        if (glass) GlassToastPill(toast) else ToastPill(toast)
                    }
                }
            },
        ) { measurables, constraints ->
            val width = constraints.maxWidth - 2 * 20.dp.roundToPx()
            val pill = measurables.single().measure(Constraints.fixedWidth(width))
            // While sliding, the popup keeps the gap below the pill so the window doesn't clip it.
            position.track = if (resting) 0 else position.gap
            position.headroom = if (glass && !resting) 24.dp.roundToPx() else 0
            layout(pill.width, position.headroom + pill.height + position.track) { pill.place(0, position.headroom) }
        }
    }
}

@Composable
private fun ToastPill(toast: ToastMessage, modifier: Modifier = Modifier) {
    val style = rowStyle()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(if (toast.text.length + toast.bold.length > 40) RoundedCornerShape(24.dp) else CircleShape)
            .background(Color(0xFF1C1C1C))
            .padding(start = 22.dp, end = if (toast.action != null) 6.dp else 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val plain = toast.bold.isEmpty()
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = if (plain) Color.White else Color.White.copy(alpha = 0.72f))) { append(toast.text) }
                withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append(toast.bold) }
            },
            style = style.copy(color = Color.White),
            // TalkBack reads it out as it appears.
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 16.dp),
        )
        if (toast.action != null) {
            FtwText(
                text = toast.action,
                style = style.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        FtwToast.dismiss()
                        toast.onAction()
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

/** The toast in the Glass style: a floating dark glass capsule, same words and action. */
@Composable
private fun GlassToastPill(toast: ToastMessage) {
    val style = rowStyle()
    val long = toast.text.length + toast.bold.length > 40
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .glass(cornerRadius = if (long) 24.dp else 28.dp, tint = Color(0xFF16171C).copy(alpha = 0.66f))
            .clip(if (long) RoundedCornerShape(24.dp) else CircleShape)
            .padding(start = 22.dp, end = if (toast.action != null) 6.dp else 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val plain = toast.bold.isEmpty()
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = if (plain) Color.White else Color.White.copy(alpha = 0.72f))) { append(toast.text) }
                withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append(toast.bold) }
            },
            style = style.copy(color = Color.White),
            // TalkBack reads it out as it appears.
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 16.dp),
        )
        if (toast.action != null) {
            FtwText(
                text = toast.action,
                style = style.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                modifier = Modifier
                    .glass(cornerRadius = 22.dp, tint = Color.White.copy(alpha = 0.14f))
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        FtwToast.dismiss()
                        toast.onAction()
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
