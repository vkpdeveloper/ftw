package com.vkpdeveloper.ftw.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * Shared reveal/line helpers for the welcome screen, plus its Drive-restore
 * state. Presentation only: CTAs and system intents stay in
 * [OnboardingScreen] / [OnboardingActivity].
 */

/**
 * Fade + 8dp rise for one line, delayed by its index so lines land one
 * after another (70ms apart).
 * Space is always reserved (graphicsLayer, not AnimatedVisibility) so
 * the layout never jumps. CTAs stay active immediately — this is
 * cosmetic only.
 */
@Composable
fun StaggeredReveal(
    index: Int,
    reduceMotion: Boolean,
    content: @Composable () -> Unit,
) {
    if (reduceMotion) {
        content()
        return
    }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(200L + index * 70L)
        shown = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(220),
        label = "stagger_alpha",
    )
    val rise by animateFloatAsState(
        targetValue = if (shown) 0f else 1f,
        animationSpec = tween(220, easing = LinearOutSlowInEasing),
        label = "stagger_rise",
    )
    Box(
        Modifier.graphicsLayer {
            this.alpha = alpha
            translationY = 8.dp.toPx() * rise
        },
    ) {
        content()
    }
}

/** "✓ …" confirmation that slides in once a grant lands. */
@Composable
fun GrantedLine(visible: Boolean, text: String) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 4 },
    ) {
        Column {
            Spacer(Modifier.height(24.dp))
            FtwText(
                text = text,
                style = FtwTheme.typography.textSmallBold,
            )
        }
    }
}

/** What the welcome screen is currently showing for a Drive restore. */
data class RestoreUiState(
    val isDone: Boolean = false,
    val busy: Boolean = false,
    val message: String = "",
    val doneSummary: String = "Restored.",
)
