package com.vkpdeveloper.ftw.onboarding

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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * Four-card welcome flow shown on first launch (or whenever
 * [com.vkpdeveloper.ftw.data.Prefs.onboardingDone] is false).
 *
 *   0. Welcome / philosophy
 *   1. Make FTW the default home app
 *   2. Pick a folder for config + finance data
 *   3. Quick gestures cheat sheet
 *
 * The activity owns the system intents (home role, SAF tree picker) and
 * passes status callbacks down so the buttons can show "Done ✓" when a
 * step is already satisfied.
 */
@Composable
fun OnboardingScreen(
    initialStep: Int,
    onStepChanged: (Int) -> Unit,
    onPickHomeRole: () -> Unit,
    isDefaultLauncher: () -> Boolean,
    onPickFolder: () -> Unit,
    isFolderSet: () -> Boolean,
    onFinish: () -> Unit,
) {
    var step by remember { mutableIntStateOf(initialStep.coerceIn(0, TOTAL_STEPS - 1)) }
    LaunchedEffect(step) { onStepChanged(step) }

    val statusBarsPadding = WindowInsets.statusBars.asPaddingValues()
    val navBarsPadding = WindowInsets.navigationBars.asPaddingValues()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = statusBarsPadding.calculateTopPadding() + 24.dp)
                .padding(horizontal = 32.dp),
        ) {
            StepIndicator(currentStep = step, totalSteps = TOTAL_STEPS)
            Spacer(Modifier.height(48.dp))

            when (step) {
                0 -> WelcomeCard()
                1 -> DefaultLauncherCard(isDefaultLauncher = isDefaultLauncher())
                2 -> RootFolderCard(isFolderSet = isFolderSet())
                else -> GesturesCard()
            }
        }

        BottomCtaBar(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = navBarsPadding.calculateBottomPadding() + 32.dp)
                .padding(horizontal = 32.dp),
            step = step,
            isDefaultLauncher = isDefaultLauncher(),
            isFolderSet = isFolderSet(),
            onPrimary = {
                when (step) {
                    0 -> step = 1
                    1 -> {
                        if (isDefaultLauncher()) step = 2 else onPickHomeRole()
                    }
                    2 -> {
                        if (isFolderSet()) step = 3 else onPickFolder()
                    }
                    else -> onFinish()
                }
            },
            onSecondary = {
                when (step) {
                    0, 3 -> Unit  // no secondary on welcome / cheat sheet
                    1 -> step = 2  // skip home-role
                    2 -> step = 3  // skip folder pick
                }
            },
        )
    }
}

private const val TOTAL_STEPS = 4

@Composable
private fun StepIndicator(currentStep: Int, totalSteps: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(totalSteps) { index ->
            if (index > 0) Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .height(2.dp)
                    .width(if (index <= currentStep) 24.dp else 12.dp)
                    .background(
                        if (index <= currentStep) FtwTheme.colors.primary
                        else FtwTheme.colors.primaryTrans80,
                    ),
            )
        }
    }
}

@Composable
private fun WelcomeCard() {
    Column {
        FtwText(
            text = "Welcome.",
            style = FtwTheme.typography.textLarge,
        )
        Spacer(Modifier.height(16.dp))
        FtwText(
            text = "FTW is a quiet launcher.",
            style = FtwTheme.typography.textMedium,
        )
        Spacer(Modifier.height(8.dp))
        FtwText(
            text = "Just text. No icons, no ads, no suggestions feed. Setup takes about thirty seconds.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
        )
    }
}

@Composable
private fun DefaultLauncherCard(isDefaultLauncher: Boolean) {
    Column {
        FtwText(
            text = "Make FTW your home app.",
            style = FtwTheme.typography.textLarge,
        )
        Spacer(Modifier.height(16.dp))
        FtwText(
            text = "FTW only takes over the home button when it's set as your default home app. You can switch back any time from system Settings.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
        )
        if (isDefaultLauncher) {
            Spacer(Modifier.height(24.dp))
            FtwText(
                text = "✓ Already your home app.",
                style = FtwTheme.typography.textSmallBold,
            )
        }
    }
}

@Composable
private fun RootFolderCard(isFolderSet: Boolean) {
    Column {
        FtwText(
            text = "Pick a folder for your settings.",
            style = FtwTheme.typography.textLarge,
        )
        Spacer(Modifier.height(16.dp))
        FtwText(
            text = "FTW saves your settings to a config.json file you own. Sync that folder with Syncthing, Dropbox, git, or just keep it on the device. Money-log files (if you turn them on later) live here too.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
        )
        if (isFolderSet) {
            Spacer(Modifier.height(24.dp))
            FtwText(
                text = "✓ Folder set.",
                style = FtwTheme.typography.textSmallBold,
            )
        }
    }
}

@Composable
private fun GesturesCard() {
    Column {
        FtwText(
            text = "Quick gestures.",
            style = FtwTheme.typography.textLarge,
        )
        Spacer(Modifier.height(20.dp))
        GestureLine("Swipe up", "App drawer + universal search")
        GestureLine("Swipe down", "Notifications (or search)")
        GestureLine("Long-press home", "Settings")
        GestureLine("Long-press a slot", "Set an app there")
        GestureLine("Type a name", "Apps, contacts, math, FX, system commands")
    }
}

@Composable
private fun GestureLine(action: String, description: String) {
    Column(Modifier.padding(vertical = 6.dp)) {
        FtwText(
            text = action,
            style = FtwTheme.typography.textSmallBold,
        )
        FtwText(
            text = description,
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
        )
    }
}

@Composable
private fun BottomCtaBar(
    modifier: Modifier,
    step: Int,
    isDefaultLauncher: Boolean,
    isFolderSet: Boolean,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    val primaryLabel = when (step) {
        0 -> "NEXT"
        1 -> if (isDefaultLauncher) "NEXT" else "MAKE FTW MY HOME APP"
        2 -> if (isFolderSet) "NEXT" else "CHOOSE FOLDER"
        else -> "GET STARTED"
    }
    val secondaryLabel = when (step) {
        1 -> "Skip"
        2 -> "Skip"
        else -> null
    }

    // Text-based CTAs to match the rest of FTW: bold primary, muted
    // secondary, no filled buttons, no rounded shapes.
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
                    .clickable { onSecondary() }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            )
        } else {
            // Spacer so the primary CTA always lands on the right.
            Spacer(Modifier.width(1.dp))
        }
        FtwText(
            text = primaryLabel,
            style = FtwTheme.typography.textSmallBold,
            modifier = Modifier
                .clickable { onPrimary() }
                .padding(vertical = 12.dp, horizontal = 4.dp),
        )
    }
}

/**
 * Compose's WindowInsets API needs a Density, but PaddingValues from a
 * Composable scope is fine — kept as a small helper to keep the call
 * sites tidy.
 */
