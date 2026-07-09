package com.vkpdeveloper.ftw.onboarding

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * Onboarding finance tease: a mock bank SMS slides in, then the logged
 * spend pops in beneath it. Cycles through a few merchants. All data is
 * fake — no SMS access, no repository, no permissions involved.
 */
private data class DemoSpend(
    val sms: String,
    val logged: String,
)

private val SPEND_SCRIPT = listOf(
    DemoSpend(
        "AXISBK: INR 340.00 spent at SWIGGY on card x4291",
        "₹340 · Swiggy → food ✓",
    ),
    DemoSpend(
        "AXISBK: INR 180.00 spent at BLUE TOKAI on card x4291",
        "₹180 · Blue Tokai → coffee ✓",
    ),
    DemoSpend(
        "AXISBK: INR 96.00 spent at METRO on card x4291",
        "₹96 · Metro → transit ✓",
    ),
)

@Composable
fun OnboardingDemoFinance(reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var index by remember { mutableIntStateOf(0) }
    var smsVisible by remember { mutableStateOf(reduceMotion) }
    var logVisible by remember { mutableStateOf(reduceMotion) }
    var contentAlpha by remember { mutableStateOf(1f) }

    if (!reduceMotion) {
        LaunchedEffect(Unit) {
            delay(500)
            while (true) {
                contentAlpha = 1f
                smsVisible = true
                delay(700)
                logVisible = true
                context.hapticTick()
                delay(2200)
                contentAlpha = 0f
                delay(200)
                smsVisible = false
                logVisible = false
                index = (index + 1) % SPEND_SCRIPT.size
                delay(150)
            }
        }
    }

    val spend = SPEND_SCRIPT[index]
    Column(modifier = modifier.fillMaxWidth().alpha(contentAlpha)) {
        // Fixed-height stage so the page doesn't jump between cycles.
        Box(Modifier.height(72.dp)) {
            androidx.compose.animation.AnimatedVisibility(
                visible = smsVisible,
                enter = if (reduceMotion) {
                    fadeIn(tween(0))
                } else {
                    fadeIn(tween(220)) + slideInVertically(tween(220)) { -it / 4 }
                },
                exit = fadeOut(tween(100)),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(FtwTheme.colors.primaryShade)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    FtwText(
                        text = spend.sms,
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primaryTrans80,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.height(28.dp)) {
            androidx.compose.animation.AnimatedVisibility(
                visible = logVisible,
                enter = if (reduceMotion) {
                    fadeIn(tween(0))
                } else {
                    fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.96f)
                },
                exit = fadeOut(tween(100)),
            ) {
                FtwText(
                    text = spend.logged,
                    style = FtwTheme.typography.textSmallBold,
                )
            }
        }
    }
}
