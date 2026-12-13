package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.tips.LauncherTip
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Above the dock while CalmOS isn't the home app: a tap asks for the home
 * role, the ✕ puts it away for good.
 */
@Composable
fun MakeHomeCapsule(onClick: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val press = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .homePress(press)
            .homeSurface(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = "Make CalmOS your home",
            style = FtwTheme.typography.textSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            modifier = Modifier
                .clickable(interactionSource = press, indication = homeIndication(), role = Role.Button, onClick = onClick)
                .padding(start = 22.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
        )
        Icon(
            painter = painterResource(R.drawable.ic_hi_close),
            contentDescription = "Not now",
            tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
            modifier = Modifier
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClose)
                .padding(15.dp)
                .size(18.dp),
        )
    }
}

/** The day's tip, as one quiet line above the dock. [tip] null keeps the last one on screen while it fades. */
@Composable
fun HomeTipLine(tip: LauncherTip?, visible: Boolean, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(tip) }
    if (tip != null) last = tip
    AnimatedVisibility(
        visible = visible && tip != null,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
        modifier = modifier,
    ) {
        val shown = last ?: return@AnimatedVisibility
        Column(
            modifier = Modifier.padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(
                text = shown.title,
                glow = true,
                style = FtwTheme.typography.textSmallBold,
                alpha = 0.7f,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            FtwText(
                text = shown.body,
                glow = true,
                style = FtwTheme.typography.textSmall,
                alpha = 0.55f,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * Runs [onGesture] once the next touch anywhere inside ends, a tap or a swipe
 * alike. It only watches: the touch still does whatever it would have done.
 */
fun Modifier.onNextGesture(enabled: Boolean, onGesture: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
            onGesture()
        }
    }

/**
 * The bedside clock's touches. All of them stop here, so home under the
 * clock never reacts; a long-press anywhere runs [onLongPress].
 */
fun Modifier.bedsideClockTouches(onLongPress: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false).consume()
        val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            do {
                val event = awaitPointerEvent()
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            true
        }
        if (released == null) {
            onLongPress()
            do {
                val event = awaitPointerEvent()
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

/** "Hide until unplugged", under the bedside clock for a few seconds after a long-press. */
@Composable
fun BedsideHideCapsule(visible: Boolean, onHide: () -> Unit, onTimeout: () -> Unit, modifier: Modifier = Modifier) {
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        delay(BEDSIDE_HIDE_SHOWN_MS)
        onTimeout()
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(200)),
        modifier = modifier,
    ) {
        EditHomePrompt(text = "Hide until unplugged", onClick = onHide)
    }
}

private const val BEDSIDE_HIDE_SHOWN_MS = 4_000L

/**
 * Double-tap on home with the lock service off used to do nothing at all.
 * The first time, a toast says so and offers to turn it on; after that it
 * stays quiet, as before.
 */
object DoubleTapLockHint {
    private val asks = MutableStateFlow(0L)

    private const val WHY = "Double-tap empty space on home to lock the phone."

    fun onDoubleTapWhileOff(context: Context) {
        // Before Android 9 double-tap locks without the service; its switch is in Settings.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val prefs = Prefs(context)
        if (prefs.doubleTapLockHintShown) return
        prefs.doubleTapLockHintShown = true
        FtwToast.show(
            context,
            ToastMessage(
                text = "Double-tap to lock is off",
                action = "Turn on",
                long = true,
                onAction = { asks.value = SystemClock.elapsedRealtime() },
            ),
        )
    }

    /** Hosts the ask that follows Turn on. Put it once on the home page. */
    @Composable
    fun Host() {
        val context = LocalContext.current
        val prefs = remember { Prefs(context) }
        val ask by asks.collectAsStateWithLifecycle()
        // Only a Turn on pressed after home first appeared counts; a recreated home must not ask again.
        var seen by rememberSaveable { mutableLongStateOf(ask) }
        CapabilityEnabler(prefs) { enable ->
            LaunchedEffect(ask) {
                if (ask <= seen) return@LaunchedEffect
                seen = ask
                enable(PermissionStatus.Capability.ACCESSIBILITY, WHY)
            }
        }
    }
}
