package com.vkpdeveloper.ftw.ui.compose.widgets

import android.content.Context
import android.os.Handler
import android.os.Looper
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
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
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
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import kotlinx.coroutines.delay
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

/** Pins the toast to the bottom centre of the window, wherever its host sits. */
private object BottomOfWindow : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ) = IntOffset((windowSize.width - popupContentSize.width) / 2, windowSize.height - popupContentSize.height)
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
    val mine = FtwToast.hosts.lastOrNull() === token
    var shown by remember { mutableStateOf<ToastMessage?>(null) }
    val visible = remember { MutableTransitionState(false) }
    if (mine && message != null) shown = message
    visible.targetState = mine && message != null

    LaunchedEffect(message?.id) {
        val showing = message ?: return@LaunchedEffect
        delay(if (showing.action != null) 6000 else if (showing.long) 4000 else 2500)
        if (FtwToast.current.value?.id == showing.id) FtwToast.dismiss()
    }

    val toast = shown ?: return
    if (!visible.currentState && !visible.targetState) return
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Popup(popupPositionProvider = BottomOfWindow, properties = PopupProperties(focusable = false)) {
        AnimatedVisibility(
            visibleState = visible,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 3 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 3 },
        ) {
            val lift = if (aboveDock ?: FtwToast.hosts.any { it.aboveDock == true }) DOCK_BOTTOM_MARGIN + DOCK_HEIGHT + 10.dp else 12.dp
            ToastPill(toast, Modifier.padding(start = 20.dp, end = 20.dp, bottom = bottom + lift))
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
            modifier = Modifier.weight(1f).padding(vertical = 16.dp),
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
