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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface

enum class TourStep { HOME, SEARCH, LONG_PRESS, DEFAULT_HOME }

/**
 * First-run hints drawn over the real home screen. [searchBounds] and
 * [nameBounds] are in root coordinates; a missing target just shows the hint
 * without a cut-out.
 */
@Composable
fun HomeTour(
    step: TourStep,
    searchBounds: Rect?,
    nameBounds: Rect?,
    findAppsBounds: Rect?,
    onFindApps: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    onSetDefault: () -> Unit,
) {
    val density = LocalDensity.current
    // An empty home has no name to long-press: the last tip points at Find apps instead.
    val findApps = step == TourStep.LONG_PRESS && findAppsBounds != null
    val target = when {
        step == TourStep.SEARCH -> searchBounds
        findApps -> findAppsBounds
        step == TourStep.LONG_PRESS -> nameBounds?.inflate(with(density) { 10.dp.toPx() })
        else -> null
    }
    val radius = with(density) {
        when {
            step == TourStep.SEARCH -> (DOCK_HEIGHT / 2).toPx()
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
                        step == TourStep.SEARCH || step == TourStep.LONG_PRESS -> onNext()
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
                        body = "Only the apps you add live here. Everything else is one search away.",
                        primary = "Next",
                        secondary = "Skip",
                        onPrimary = onNext,
                        onSecondary = onSkip,
                    )
                    TourStep.SEARCH -> Hint(
                        text = "Tap here to find anything: apps, people, sums, money.",
                        above = searchBounds,
                        onNext = onNext,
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
