package com.vkpdeveloper.ftw.onboarding

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * Self-typing universal-search demo for onboarding. Types a scripted
 * query character by character, pops the "result" in with the app's
 * menu-pop idiom, holds, fades, and moves to the next query. Pure
 * state + delay — no IME, no real search plumbing. Values are
 * hard-coded on purpose (no CurrencyHelper / network).
 */
private data class DemoStep(
    val query: String,
    val resultTitle: String,
    val resultCaption: String? = null,
)

private val DEMO_SCRIPT = listOf(
    DemoStep("128*7", "= 896"),
    DemoStep("50 usd", "= 4,187 INR"),
    DemoStep("torch", "Torch", "System command"),
    DemoStep("time in tokyo", "9:41 PM", "Tokyo · tomorrow"),
)

@Composable
fun OnboardingDemoSearch(reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var typed by remember { mutableStateOf(if (reduceMotion) DEMO_SCRIPT[0].query else "") }
    var result by remember { mutableStateOf(if (reduceMotion) DEMO_SCRIPT[0] else null) }
    var contentAlpha by remember { mutableStateOf(1f) }

    if (!reduceMotion) {
        LaunchedEffect(Unit) {
            // Let the page slide finish before the demo starts talking.
            delay(500)
            var index = 0
            while (true) {
                val step = DEMO_SCRIPT[index]
                contentAlpha = 1f
                typed = ""
                result = null
                for (ch in step.query) {
                    typed += ch
                    delay(Random.nextLong(55, 90))
                }
                delay(350)
                result = step
                context.hapticTick()
                delay(1400)
                contentAlpha = 0f
                delay(200)
                index = (index + 1) % DEMO_SCRIPT.size
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FtwTheme.colors.primaryShade)
            .padding(16.dp),
    ) {
        Column(Modifier.alpha(contentAlpha)) {
            QueryLine(typed = typed, reduceMotion = reduceMotion)
            Spacer(Modifier.height(12.dp))
            // Fixed-height slot so the panel doesn't jump between steps.
            Box(Modifier.height(56.dp)) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = result != null,
                    enter = if (reduceMotion) {
                        fadeIn(tween(0))
                    } else {
                        fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.96f)
                    },
                    exit = fadeOut(tween(100)),
                ) {
                    result?.let { DemoResultRow(it.resultTitle, it.resultCaption) }
                }
            }
        }
    }
}

@Composable
private fun QueryLine(typed: String, reduceMotion: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (typed.isEmpty()) {
            FtwText(
                text = "Search anything…",
                style = FtwTheme.typography.textMedium,
                color = FtwTheme.colors.primaryTrans50,
            )
        } else {
            FtwText(
                text = typed,
                style = FtwTheme.typography.textMedium,
            )
        }
        if (!reduceMotion) {
            Spacer(Modifier.width(3.dp))
            BlinkingCursor()
        }
    }
}

@Composable
private fun BlinkingCursor() {
    // Snap blink (on/off), not a fade — matches a real terminal caret.
    val transition = rememberInfiniteTransition(label = "cursor")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = 980
                1f at 0 using LinearEasing
                1f at 480 using LinearEasing
                0f at 500 using LinearEasing
                0f at 980 using LinearEasing
            },
        ),
        label = "cursor_alpha",
    )
    Box(
        Modifier
            .width(2.dp)
            .height(20.dp)
            .alpha(alpha)
            .background(FtwTheme.colors.primary),
    )
}

/**
 * Mock result row mimicking the drawer's CalculatorRow metrics —
 * textLarge answer plus a muted caption. Deliberately NOT backed by a
 * SearchResult and not clickable.
 */
@Composable
fun DemoResultRow(title: String, caption: String? = null) {
    Column {
        FtwText(
            text = title,
            style = FtwTheme.typography.textLarge,
        )
        if (caption != null) {
            FtwText(
                text = caption,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
        }
    }
}
