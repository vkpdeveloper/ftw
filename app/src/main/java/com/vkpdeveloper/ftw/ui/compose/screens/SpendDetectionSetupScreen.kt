package com.vkpdeveloper.ftw.ui.compose.screens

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * Guided, one-capability-at-a-time wizard for turning on the spending
 * tracker. Reached from the "Spending tracker setup" banner in
 * Settings → Finance → Spents.
 *
 * Unlike the flat [SetupScreen] hub, this walks the user through the
 * five capabilities spend detection depends on in dependency order, so
 * they grant them one by one with context for each. The hosting
 * [com.vkpdeveloper.ftw.ui.SetupFragment] wires [onEnable] to the same
 * ActivityResult launchers the hub uses.
 */
private val SPEND_STEPS = listOf(
    Capability.FINANCE_FOLDER,
    Capability.SMS,
    Capability.NOTIFICATION_LISTENER,
    Capability.OVERLAY,
    Capability.BATTERY_OPTIMIZATION,
)

@Composable
fun SpendDetectionSetupScreen(
    prefs: Prefs,
    onEnable: (Capability) -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Granting via system settings sends the user out of the app; bump
    // on resume so the row reflects the new state when they return.
    var refreshTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
    }

    var step by remember { mutableIntStateOf(0) }
    val capability = SPEND_STEPS[step]
    val isLast = step == SPEND_STEPS.lastIndex

    @Suppress("UNUSED_VARIABLE")
    val tick = refreshTick
    val isGranted = PermissionStatus.isGranted(context, prefs, capability)

    val navBarsPadding = WindowInsets.navigationBars.asPaddingValues()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 64.dp)
                .padding(horizontal = 32.dp),
        ) {
            StepDots(current = step, total = SPEND_STEPS.size)
            Spacer(Modifier.height(48.dp))

            FtwText(
                text = "Spend detection · step ${step + 1} of ${SPEND_STEPS.size}",
                style = FtwTheme.typography.textSmallBold,
                color = FtwTheme.colors.primaryTrans80,
                alpha = 0.7f,
            )
            Spacer(Modifier.height(16.dp))
            FtwText(text = stepTitle(capability), style = FtwTheme.typography.textLarge)
            Spacer(Modifier.height(16.dp))
            FtwText(
                text = stepDescription(capability),
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
            )
            if (isGranted) {
                Spacer(Modifier.height(24.dp))
                FtwText(text = "✓ Already enabled.", style = FtwTheme.typography.textSmallBold)
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = navBarsPadding.calculateBottomPadding() + 32.dp)
                .padding(horizontal = 32.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (!isGranted) {
                FtwText(
                    text = "Skip",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans80,
                    modifier = Modifier
                        .clickable { if (isLast) onDone() else step++ }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                )
            } else {
                Spacer(Modifier.width(1.dp))
            }
            FtwText(
                text = when {
                    !isGranted -> "ENABLE"
                    isLast -> "DONE"
                    else -> "NEXT"
                },
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable {
                        when {
                            !isGranted -> onEnable(capability)
                            isLast -> onDone()
                            else -> step++
                        }
                    }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            )
        }
    }
}

private fun stepTitle(capability: Capability): String = when (capability) {
    Capability.FINANCE_FOLDER -> "Pick a sync folder."
    Capability.SMS -> "Read bank SMS."
    Capability.NOTIFICATION_LISTENER -> "Read bank notifications."
    Capability.OVERLAY -> "Show the categoriser anywhere."
    Capability.BATTERY_OPTIMIZATION -> "Keep running in the background."
    else -> ""
}

private fun stepDescription(capability: Capability): String = when (capability) {
    Capability.FINANCE_FOLDER ->
        "Detected spends are written to weekly files in this folder, so you own the data. Without it there's nowhere to save them."
    Capability.SMS ->
        "When a bank or wallet SMS arrives, FTW reads the amount and merchant and pops up a one-tap categoriser."
    Capability.NOTIFICATION_LISTENER ->
        "Some banks only push a notification instead of an SMS. This lets FTW catch those too."
    Capability.OVERLAY ->
        "Lets the one-tap money-log pop-up appear on top of whichever app you're using."
    Capability.BATTERY_OPTIMIZATION ->
        "Stops Android from putting FTW to sleep so SMS and notifications get caught reliably."
    else -> ""
}

@Composable
private fun StepDots(current: Int, total: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(total) { index ->
            if (index > 0) Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .height(2.dp)
                    .width(if (index <= current) 24.dp else 12.dp)
                    .background(
                        if (index <= current) FtwTheme.colors.primary
                        else FtwTheme.colors.primaryTrans80,
                    ),
            )
        }
    }
}
