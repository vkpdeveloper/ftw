package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
 * Settings → System → Setup. Single page that lists every optional
 * capability FTW supports, shows whether it's currently enabled, and
 * gives the user a one-tap path to enable it.
 *
 * The screen is a thin renderer; the hosting [com.vkpdeveloper.ftw.ui.SetupFragment]
 * wires the lambdas to ActivityResultContracts and system-settings
 * intents.
 */
@Composable
fun SetupScreen(
    prefs: Prefs,
    onEnable: (Capability) -> Unit,
    onRerunOnboarding: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Bump on resume so granting a capability via system settings (which
    // sends the user out of the app) refreshes the row state on return.
    var refreshTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
    }

    fun granted(c: Capability): Boolean {
        @Suppress("UNUSED_VARIABLE")
        val tick = refreshTick
        return PermissionStatus.isGranted(context, prefs, c)
    }

    val statusBarsPadding = WindowInsets.statusBars.asPaddingValues()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = statusBarsPadding.calculateTopPadding() + 3.dp, bottom = 28.dp),
    ) {
        FtwText(
            text = "SETUP",
            style = FtwTheme.typography.textSmallBold,
        )
        Spacer(Modifier.height(6.dp))
        FtwText(
            text = "Turn things on as you need them. Nothing here is required to use FTW — every feature works on its own.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
            alpha = 0.8f,
        )
        Spacer(Modifier.height(24.dp))

        // ─── Essentials ─────────────────────────────────────────────
        SectionHeader("Essentials")
        SetupRow(
            label = "Set FTW as home app",
            description = "FTW only takes over the home button when it's your default home app.",
            granted = granted(Capability.DEFAULT_LAUNCHER),
            onClick = { onEnable(Capability.DEFAULT_LAUNCHER) },
        )
        SetupRow(
            label = "Pick a sync folder",
            description = "Where config.json and money-log files live. Sync it via Syncthing, Dropbox, or anything that watches a folder.",
            granted = granted(Capability.FINANCE_FOLDER),
            onClick = { onEnable(Capability.FINANCE_FOLDER) },
        )

        Spacer(Modifier.height(20.dp))

        // ─── Search ─────────────────────────────────────────────────
        SectionHeader("Search")
        SetupRow(
            label = "Find contacts in the drawer",
            description = "Type a name into the drawer to pull up matching contacts.",
            granted = granted(Capability.CONTACTS),
            onClick = { onEnable(Capability.CONTACTS) },
        )
        SetupRow(
            label = "Tap a contact to call",
            description = "Skip the dialer — tap a contact result and it places the call directly.",
            granted = granted(Capability.CALL_PHONE),
            onClick = { onEnable(Capability.CALL_PHONE) },
        )

        Spacer(Modifier.height(20.dp))

        // ─── Spending tracker ───────────────────────────────────────
        SectionHeader("Spending tracker")
        SetupRow(
            label = "Auto-detect spends from SMS",
            description = "When a bank or wallet SMS arrives, FTW reads the amount and pops up a one-tap categoriser.",
            granted = granted(Capability.SMS),
            onClick = { onEnable(Capability.SMS) },
        )
        SetupRow(
            label = "Auto-detect spends from notifications",
            description = "Same idea, for banks that only push notifications instead of SMS.",
            granted = granted(Capability.NOTIFICATION_LISTENER),
            onClick = { onEnable(Capability.NOTIFICATION_LISTENER) },
        )
        SetupRow(
            label = "Show the categoriser over other apps",
            description = "Lets the money-log pop-up appear on top of whichever app you're using.",
            granted = granted(Capability.OVERLAY),
            onClick = { onEnable(Capability.OVERLAY) },
        )
        SetupRow(
            label = "Keep running in the background",
            description = "Stops Android from putting FTW to sleep so SMS and notifications get caught reliably.",
            granted = granted(Capability.BATTERY_OPTIMIZATION),
            onClick = { onEnable(Capability.BATTERY_OPTIMIZATION) },
        )

        Spacer(Modifier.height(20.dp))

        // ─── Home screen ────────────────────────────────────────────
        SectionHeader("Home screen")
        SetupRow(
            label = "Show today's screen time",
            description = "Shows the screen-time chip on the home screen, pulled from Digital Wellbeing.",
            granted = granted(Capability.USAGE_STATS),
            onClick = { onEnable(Capability.USAGE_STATS) },
        )
        SetupRow(
            label = "Send budget reminders",
            description = "Lets FTW post the monthly investment nudge and budget reminder.",
            granted = granted(Capability.POST_NOTIFICATIONS),
            onClick = { onEnable(Capability.POST_NOTIFICATIONS) },
        )

        Spacer(Modifier.height(20.dp))

        // ─── Gestures ───────────────────────────────────────────────
        SectionHeader("Gestures")
        SetupRow(
            label = "Double-tap to lock",
            description = "Double-tap anywhere on the home screen to lock the phone.",
            granted = granted(Capability.ACCESSIBILITY),
            onClick = { onEnable(Capability.ACCESSIBILITY) },
        )

        Spacer(Modifier.height(28.dp))

        // Re-run welcome flow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onRerunOnboarding() }
                .padding(vertical = 12.dp),
        ) {
            FtwText(
                text = "Re-run welcome flow",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            FtwText(
                text = "Open",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd),
                color = FtwTheme.colors.primaryTrans80,
            )
        }

        Spacer(Modifier.height(64.dp))
    }
}

@Composable
private fun SectionHeader(text: String) {
    FtwText(
        text = text.uppercase(),
        style = FtwTheme.typography.textSmallBold,
        color = FtwTheme.colors.primaryTrans80,
        alpha = 0.7f,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun SetupRow(
    label: String,
    description: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !granted, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            FtwText(
                text = label,
                style = FtwTheme.typography.textSmall,
                alpha = if (granted) 0.7f else 1f,
            )
            Spacer(Modifier.height(2.dp))
            FtwText(
                text = description,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                alpha = 0.7f,
            )
        }
        Spacer(Modifier.padding(horizontal = 8.dp))
        FtwText(
            text = if (granted) "✓" else "Enable",
            style = FtwTheme.typography.textSmallBold,
            color = if (granted) FtwTheme.colors.primary else FtwTheme.colors.primary,
            alpha = if (granted) 0.6f else 1f,
        )
    }
}
