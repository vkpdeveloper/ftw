package com.vkpdeveloper.ftw.ui.compose.screens.home

import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.content.Context
import android.os.Build
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface

/** Saved by name in Prefs while the tour shows, so new steps only ever go on the end. */
enum class TourStep {
    HOME, SEARCH, LONG_PRESS, DEFAULT_HOME, VIEWS, GESTURES, USAGE;

    companion object {
        /**
         * The step after [step], or null when the tour is done. Until CalmOS
         * holds the home role ([isDefault]) the home button leaves, so that is
         * asked straight after the first panel. An [emptyHome] has no name to
         * long-press: its last step points at Find apps instead, which ends the
         * tour, so it comes after the usage question.
         */
        fun after(step: TourStep, isDefault: Boolean, emptyHome: Boolean): TourStep? = when (step) {
            HOME -> if (isDefault) SEARCH else DEFAULT_HOME
            DEFAULT_HOME -> SEARCH
            SEARCH -> VIEWS
            VIEWS -> if (emptyHome) GESTURES else LONG_PRESS
            LONG_PRESS -> if (emptyHome) null else GESTURES
            GESTURES -> USAGE
            USAGE -> if (emptyHome) LONG_PRESS else null
        }

        /** Skip still asks the usage question once, then the tour ends where [after] says. */
        fun afterSkip(step: TourStep, usageAsked: Boolean): TourStep? =
            USAGE.takeIf { !usageAsked && step != USAGE }

        /** "Notifications, Tasks and Settings are one tap away here." for the views in the dock. */
        fun viewsLine(views: List<HomeView>): String {
            val names = views.filter { it != HomeView.ESSENTIALS }.map { it.label }
            val list = when (names.size) {
                0 -> return "Your views are one tap away here."
                1 -> return "${names[0]} is one tap away here."
                else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
            }
            return "$list are one tap away here."
        }

        fun gesturesLine(lockOn: Boolean): String =
            if (lockOn) "Swipe down for notifications. Double-tap to lock."
            else "Swipe down for notifications. Double-tap to lock (turn on in Settings)."
    }
}

/** Whether double-tap to lock works now: the accessibility service on Android 9 and up, the old switch before. */
private fun doubleTapLockOn(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessServiceEnabled(context) else Prefs(context).lockModeOn

/**
 * First-run hints drawn over the real home screen. [dockBounds] (the dock's
 * search pill and view button) and [nameBounds] are in root coordinates; a
 * missing target just shows the hint without a cut-out. [onShareUsage] gets
 * the answer to the last panel's question.
 */
@Composable
fun HomeTour(
    step: TourStep,
    dockBounds: Rect?,
    nameBounds: Rect?,
    findAppsBounds: Rect?,
    views: List<HomeView>,
    onFindApps: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    onSetDefault: () -> Unit,
    onShareUsage: (Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    // Read when the step shows: a tour replayed after turning these on says so.
    val captureOn = remember(step) { AiGate.isOn(context) }
    val lockOn = remember(step) { doubleTapLockOn(context) }
    // The dock's search pill is everything left of the view circle; the circle is the rest.
    val searchBounds = dockBounds?.let { dock ->
        with(density) {
            Rect(
                left = dock.left + DOCK_SIDE_PADDING.toPx(),
                top = dock.top,
                right = dock.right - (DOCK_SIDE_PADDING + DOCK_HEIGHT + DOCK_GAP).toPx(),
                bottom = dock.bottom,
            )
        }
    }
    val viewBounds = dockBounds?.let { dock ->
        with(density) {
            Rect(
                left = dock.right - (DOCK_SIDE_PADDING + DOCK_HEIGHT).toPx(),
                top = dock.top,
                right = dock.right - DOCK_SIDE_PADDING.toPx(),
                bottom = dock.bottom,
            )
        }
    }
    // An empty home has no name to long-press: that tip points at Find apps instead.
    val findApps = step == TourStep.LONG_PRESS && findAppsBounds != null
    val target = when {
        step == TourStep.SEARCH -> searchBounds
        step == TourStep.VIEWS -> viewBounds
        findApps -> findAppsBounds
        step == TourStep.LONG_PRESS -> nameBounds?.inflate(with(density) { 10.dp.toPx() })
        else -> null
    }
    val radius = with(density) {
        when {
            step == TourStep.SEARCH || step == TourStep.VIEWS -> (DOCK_HEIGHT / 2).toPx()
            findApps && target != null -> target.height / 2
            else -> 18.dp.toPx()
        }
    }
    val ringGap = with(density) { 6.dp.toPx() }
    val ringWidth = with(density) { 1.5.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // Taps outside the panel move the tour on; nothing underneath
            // reacts while it is showing.
            .pointerInput(step, target, findApps) {
                detectTapGestures { at ->
                    when {
                        findApps && target?.contains(at) == true -> onFindApps()
                        step == TourStep.SEARCH || step == TourStep.VIEWS ||
                            step == TourStep.LONG_PRESS || step == TourStep.GESTURES -> onNext()
                    }
                }
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
        ) {
            drawRect(Color.Black.copy(alpha = 0.78f))
            if (target != null) {
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = target.topLeft,
                    size = target.size,
                    cornerRadius = CornerRadius(radius),
                    blendMode = BlendMode.Clear,
                )
                val ring = target.inflate(ringGap)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.9f),
                    topLeft = ring.topLeft,
                    size = ring.size,
                    cornerRadius = CornerRadius(radius + ringGap),
                    style = Stroke(width = ringWidth),
                )
            }
        }

        AnimatedContent(
            targetState = step,
            transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
            modifier = Modifier.fillMaxSize(),
            label = "homeTour",
        ) { current ->
            Box(modifier = Modifier.fillMaxSize()) {
                when (current) {
                    TourStep.HOME -> TourPanel(
                        title = "This is home",
                        body = "Only the apps you choose live here.",
                        primary = "Next",
                        secondary = "Skip",
                        onPrimary = onNext,
                        onSecondary = onSkip,
                    )
                    TourStep.SEARCH -> Hint(
                        text = "Find anything: apps, people, sums, currency.",
                        above = searchBounds,
                        onNext = onNext,
                        // Capture only works with AI on.
                        sub = if (captureOn) "Hold it to capture a task or spend." else null,
                    )
                    TourStep.VIEWS -> Hint(
                        text = TourStep.viewsLine(views),
                        above = viewBounds,
                        onNext = onNext,
                        sub = "Or swipe sideways on it to switch.",
                    )
                    TourStep.GESTURES -> Hint(
                        text = TourStep.gesturesLine(lockOn),
                        above = null,
                        onNext = onNext,
                    )
                    TourStep.USAGE -> TourPanel(
                        title = "Share anonymous feature usage?",
                        body = "Which features you use, never what you type, your apps, contacts, messages or money. " +
                            "You can change it any time in Settings > About CalmOS > Privacy.",
                        primary = "Share",
                        secondary = "Don't share",
                        onPrimary = { onShareUsage(true) },
                        onSecondary = { onShareUsage(false) },
                    )
                    TourStep.LONG_PRESS -> if (findApps) Hint(
                        text = "Start with the apps you use most.",
                        above = searchBounds,
                        onNext = onNext,
                        sub = "Tap Find apps",
                    ) else Hint(
                        text = "Long-press any name to rename it, remove it or see app info.",
                        // Kept clear of the dimmed names so it reads cleanly.
                        above = searchBounds,
                        onNext = onNext,
                    )
                    TourStep.DEFAULT_HOME -> TourPanel(
                        title = "Make CalmOS your home",
                        body = "So the home button brings you here, not back to the old launcher.",
                        primary = "Set as home",
                        secondary = "Later",
                        onPrimary = onSetDefault,
                        onSecondary = onNext,
                    )
                }
            }
        }
    }
}

@Composable
private fun BoxScope.TourPanel(
    title: String,
    body: String,
    primary: String,
    secondary: String,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    val glass = isGlass
    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .then(
                // Glass: a floating sheet, inset from the edges with all corners round.
                if (glass) Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 10.dp)
                    .homeSurface(RoundedCornerShape(34.dp), 34.dp)
                else Modifier
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(sheetSurface()),
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .then(if (glass) Modifier else Modifier.navigationBarsPadding())
            .padding(horizontal = 24.dp)
            .padding(top = 28.dp, bottom = 20.dp),
    ) {
        FtwText(text = title, style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(10.dp))
        FtwText(text = body, style = FtwTheme.typography.textSmall, alpha = 0.7f)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton(secondary, modifier = Modifier.weight(1f), onClick = onSecondary)
            SolidButton(primary, modifier = Modifier.weight(1f), onClick = onPrimary)
        }
    }
}

/**
 * Hint text placed just above [above], or centred when there is none. A tap
 * anywhere moves on; the Next button is the same step for TalkBack, which
 * also reads the hint out as it appears.
 */
@Composable
private fun Hint(text: String, above: Rect?, onNext: () -> Unit, sub: String? = null) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val gap = 22.dp
        val placement = when {
            above != null -> Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = maxHeight - with(density) { above.top.toDp() } + gap)
            else -> Modifier.align(Alignment.Center)
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = placement
                .fillMaxWidth()
                .padding(horizontal = 40.dp),
        ) {
            FtwText(
                text = text,
                style = FtwTheme.typography.textMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (sub != null) {
                Spacer(Modifier.height(10.dp))
                FtwText(text = sub, style = FtwTheme.typography.textSmall, alpha = 0.5f)
            }
            Spacer(Modifier.height(20.dp))
            SolidButton("Next", modifier = Modifier.width(160.dp), onClick = onNext)
        }
    }
}
