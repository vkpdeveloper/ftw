package com.vkpdeveloper.ftw.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * Seven-page welcome flow shown on first launch (or whenever
 * [com.vkpdeveloper.ftw.data.Prefs.onboardingDone] is false).
 *
 *   0. Hello / philosophy
 *   1. Universal search live demo
 *   2. Make FTW the default home app
 *   3. Pick a folder for config + finance data
 *   4. Restore an earlier install from Google Drive
 *   5. Finance auto-logging tease (opt-in to run its setup after)
 *   6. Gestures cheat sheet
 *
 * Restore sits after the folder step because it writes `config.json`,
 * finance files and logs into the FTW Root — there has to be a writable
 * root before it can run.
 *
 * The activity owns the system intents (home role, SAF tree picker) and
 * passes status callbacks down so the cards can show "✓" when a step is
 * already satisfied. Pages swap through the same AnimatedContent
 * slide+fade the settings screen uses, so onboarding moves like the app
 * the user is about to enter.
 */
@Composable
fun OnboardingScreen(
    initialStep: Int,
    onStepChanged: (Int) -> Unit,
    onPickHomeRole: () -> Unit,
    isDefaultLauncher: () -> Boolean,
    onPickFolder: () -> Unit,
    isFolderSet: () -> Boolean,
    onStartDriveRestore: () -> Unit,
    restoreState: () -> RestoreUiState,
    onFinish: (wantsSpendSetup: Boolean) -> Unit,
    reduceMotion: Boolean = false,
) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(initialStep.coerceIn(0, TOTAL_STEPS - 1)) }
    var wantsSpendSetup by remember { mutableStateOf(false) }
    var hasAdvanced by remember { mutableStateOf(false) }
    LaunchedEffect(step) {
        onStepChanged(step)
        if (hasAdvanced) context.hapticTick() else hasAdvanced = true
    }

    BackHandler(enabled = step > 0) { step-- }

    val navBarsPadding = WindowInsets.navigationBars.asPaddingValues()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 35.dp)
                .padding(horizontal = 32.dp),
        ) {
            StepIndicator(currentStep = step, totalSteps = TOTAL_STEPS)
            Spacer(Modifier.height(48.dp))

            AnimatedContent(
                targetState = step,
                label = "onboarding_pages",
                transitionSpec = {
                    if (reduceMotion) {
                        fadeIn(tween(140)) togetherWith fadeOut(tween(140))
                    } else {
                        // Same directional slide+fade as settings sub-nav.
                        val dir = if (targetState > initialState) 1 else -1
                        val spec = tween<IntOffset>(durationMillis = 200)
                        val fade = tween<Float>(durationMillis = 200)
                        (slideInHorizontally(spec) { w -> dir * w / 6 } + fadeIn(fade)) togetherWith
                            (slideOutHorizontally(spec) { w -> -dir * w / 6 } + fadeOut(fade))
                    }
                },
            ) { page ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        // Keep the last lines clear of the CTA bar.
                        .padding(bottom = 120.dp),
                ) {
                    when (page) {
                        0 -> HelloPage(reduceMotion)
                        1 -> SearchDemoPage(reduceMotion)
                        2 -> DefaultHomePage(isDefaultLauncher(), reduceMotion)
                        3 -> FolderPage(isFolderSet(), reduceMotion)
                        4 -> RestorePage(restoreState(), reduceMotion)
                        5 -> FinanceTeasePage(reduceMotion)
                        else -> GesturesPage(wantsSpendSetup, reduceMotion)
                    }
                }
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
            restoreState = restoreState(),
            wantsSpendSetup = wantsSpendSetup,
            onPrimary = {
                when (step) {
                    0, 1 -> step++
                    2 -> if (isDefaultLauncher()) step = 3 else onPickHomeRole()
                    3 -> if (isFolderSet()) step = 4 else onPickFolder()
                    4 -> if (restoreState().isDone) step = 5 else onStartDriveRestore()
                    5 -> step = 6
                    else -> onFinish(wantsSpendSetup)
                }
            },
            onSecondary = {
                when (step) {
                    2 -> step = 3 // skip home-role
                    3 -> step = 4 // skip folder pick
                    4 -> step = 5 // skip restore — most users are new
                    5 -> {
                        // Opt in to the finance setup wizard after onboarding.
                        wantsSpendSetup = true
                        context.hapticTick()
                        step = 6
                    }
                    else -> Unit
                }
            },
        )
    }
}

private const val TOTAL_STEPS = 7

@Composable
private fun StepIndicator(currentStep: Int, totalSteps: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(totalSteps) { index ->
            if (index > 0) Spacer(Modifier.width(6.dp))
            val reached = index <= currentStep
            val width by animateDpAsState(
                targetValue = if (reached) 24.dp else 12.dp,
                animationSpec = tween(200),
                label = "step_width",
            )
            val colorProgress by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (reached) 1f else 0f,
                animationSpec = tween(200),
                label = "step_color",
            )
            Box(
                modifier = Modifier
                    .height(2.dp)
                    .width(width)
                    .background(
                        lerp(
                            FtwTheme.colors.primaryTrans80,
                            FtwTheme.colors.primary,
                            colorProgress,
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun BottomCtaBar(
    modifier: Modifier,
    step: Int,
    isDefaultLauncher: Boolean,
    isFolderSet: Boolean,
    restoreState: RestoreUiState,
    wantsSpendSetup: Boolean,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    val primaryLabel = when (step) {
        0 -> "BEGIN"
        1 -> "NEXT"
        2 -> if (isDefaultLauncher) "NEXT" else "MAKE FTW MY HOME"
        3 -> if (isFolderSet) "NEXT" else "CHOOSE FOLDER"
        4 -> when {
            restoreState.isDone -> "NEXT"
            restoreState.busy -> "WORKING…"
            else -> "RESTORE FROM DRIVE"
        }
        5 -> "NEXT"
        else -> "GET STARTED"
    }
    val secondaryLabel = when (step) {
        2, 3 -> "Skip"
        // A restore is the exception, not the rule — most people here are new,
        // so skipping stays a first-class option rather than a hidden one.
        4 -> if (restoreState.isDone) null else "Skip"
        5 -> if (wantsSpendSetup) "✓ We'll set it up after this" else "Set it up right after →"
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
        // Fade label swaps ("MAKE FTW MY HOME" → "NEXT") instead of snapping.
        AnimatedContent(
            targetState = primaryLabel,
            label = "primary_cta",
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(140)) },
        ) { label ->
            FtwText(
                text = label,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable { onPrimary() }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            )
        }
    }
}
