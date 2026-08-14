package com.vkpdeveloper.ftw.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * The whole welcome flow: one screen, one button, then the launcher.
 *
 * Everything that used to live here (default-launcher role, folder picker,
 * finance pitch, gesture list) is now asked for in context, or from
 * Settings → Setup. A launcher is judged in the first ten seconds, and none of
 * those steps were worth spending them on: FTW works without any of them.
 *
 * The one thing that cannot wait is a Drive restore. It has to happen before
 * the user starts generating new data on a fresh install, so it gets the
 * secondary slot here rather than a page of its own.
 */
@Composable
fun OnboardingScreen(
    onStart: () -> Unit,
    onStartDriveRestore: () -> Unit,
    restoreState: RestoreUiState,
    reduceMotion: Boolean = false,
) {
    val navBarsPadding = WindowInsets.navigationBars.asPaddingValues()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 96.dp, bottom = 140.dp)
                .padding(horizontal = 32.dp),
        ) {
            StaggeredReveal(0, reduceMotion) {
                FtwText(text = "ftw", style = FtwTheme.typography.textLarge)
            }
            Spacer(Modifier.height(16.dp))
            StaggeredReveal(1, reduceMotion) {
                FtwText(
                    text = "A quiet launcher. Just text, no icons, no feed.",
                    style = FtwTheme.typography.textMedium,
                )
            }
            Spacer(Modifier.height(12.dp))
            StaggeredReveal(2, reduceMotion) {
                FtwText(
                    text = "Swipe up and start typing. Apps, contacts, math, money, commands.",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }

            if (restoreState.message.isNotBlank()) {
                Spacer(Modifier.height(28.dp))
                FtwText(
                    text = restoreState.message,
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                )
            }
            GrantedLine(visible = restoreState.isDone, text = "✓ ${restoreState.doneSummary}")
        }

        BottomCtaBar(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = navBarsPadding.calculateBottomPadding() + 32.dp)
                .padding(horizontal = 32.dp),
            restoreState = restoreState,
            onStart = onStart,
            onStartDriveRestore = onStartDriveRestore,
        )
    }
}

@Composable
private fun BottomCtaBar(
    modifier: Modifier,
    restoreState: RestoreUiState,
    onStart: () -> Unit,
    onStartDriveRestore: () -> Unit,
) {
    // Restoring is the exception, not the rule, so it stays a quiet text link
    // next to the one button that matters.
    val secondaryLabel = when {
        restoreState.isDone -> null
        restoreState.busy -> "Working…"
        else -> "Restore from Drive"
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (secondaryLabel != null) {
            FtwText(
                text = secondaryLabel,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier
                    .clickable(enabled = !restoreState.busy) { onStartDriveRestore() }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            )
        } else {
            // Spacer so the primary CTA always lands on the right.
            Spacer(Modifier.width(1.dp))
        }
        AnimatedContent(
            targetState = if (restoreState.isDone) "CARRY ON" else "START",
            label = "primary_cta",
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(140)) },
        ) { label ->
            FtwText(
                text = label,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable { onStart() }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            )
        }
    }
}
