package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
 * Settings → Setup. Every optional capability FTW supports, grouped by
 * the feature it unlocks, with a one-tap path to enable each. Nothing
 * here is required — features degrade silently without their grants.
 *
 * The screen is a thin renderer; the hosting [com.vkpdeveloper.ftw.ui.SetupFragment]
 * wires the lambdas to ActivityResultContracts and system-settings
 * intents, and swaps in the guided spend wizard.
 */

private data class SetupItem(
    val capability: Capability,
    val label: String,
    val description: String,
)

private data class SetupGroup(
    val title: String,
    val items: List<SetupItem>,
)

private val SETUP_GROUPS = listOf(
    SetupGroup(
        title = "Essentials",
        items = listOf(
            SetupItem(
                Capability.DEFAULT_LAUNCHER,
                "Set FTW as home app",
                "FTW only takes over the home button when it's your default home app.",
            ),
        ),
    ),
    SetupGroup(
        title = "Sync",
        items = listOf(
            SetupItem(
                Capability.FINANCE_FOLDER,
                "Move your files to a folder you pick",
                "FTW keeps config.json, spends and logs in its own storage. Point it at a folder instead to sync them with Syncthing, Dropbox, or anything else that watches one.",
            ),
        ),
    ),
    SetupGroup(
        title = "Search",
        items = listOf(
            SetupItem(
                Capability.CONTACTS,
                "Find contacts in the drawer",
                "Type a name into the drawer to pull up matching contacts.",
            ),
            SetupItem(
                Capability.CALL_PHONE,
                "Tap a contact to call",
                "Skip the dialer — tap a contact result and it places the call directly.",
            ),
        ),
    ),
    SetupGroup(
        title = "Spending tracker",
        items = listOf(
            SetupItem(
                Capability.SMS,
                "Auto-detect spends from SMS",
                "When a bank or wallet SMS arrives, FTW reads the amount and pops up a one-tap categoriser.",
            ),
            SetupItem(
                Capability.NOTIFICATION_LISTENER,
                "Auto-detect spends from notifications",
                "Same idea, for banks that only push notifications instead of SMS.",
            ),
            SetupItem(
                Capability.OVERLAY,
                "Show the categoriser over other apps",
                "Lets the money-log pop-up appear on top of whichever app you're using.",
            ),
            SetupItem(
                Capability.BATTERY_OPTIMIZATION,
                "Keep running in the background",
                "Stops Android from putting FTW to sleep so SMS and notifications get caught reliably.",
            ),
        ),
    ),
    SetupGroup(
        title = "Home screen",
        items = listOf(
            SetupItem(
                Capability.USAGE_STATS,
                "Show today's screen time",
                "Shows the screen-time chip on the home screen, pulled from Digital Wellbeing.",
            ),
            SetupItem(
                Capability.POST_NOTIFICATIONS,
                "Send budget reminders",
                "Lets FTW post the monthly investment nudge and budget reminder.",
            ),
        ),
    ),
    SetupGroup(
        title = "Gestures",
        items = listOf(
            SetupItem(
                Capability.ACCESSIBILITY,
                "Double-tap to lock",
                "Double-tap anywhere on the home screen to lock the phone.",
            ),
        ),
    ),
)

@Composable
fun SetupScreen(
    prefs: Prefs,
    onEnable: (Capability) -> Unit,
    onRerunOnboarding: () -> Unit,
    onOpenSpendWizard: () -> Unit,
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

    val allItems = SETUP_GROUPS.flatMap { it.items }
    val enabledCount = allItems.count { granted(it.capability) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        FtwText(
            text = "Setup",
            style = FtwTheme.typography.textLarge,
        )
        Spacer(Modifier.height(8.dp))
        FtwText(
            text = "$enabledCount of ${allItems.size} enabled. Nothing here is required — every feature works on its own. Turn things on as you need them.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(24.dp))

        SETUP_GROUPS.forEach { group ->
            SetupSectionPanel(
                group = group,
                granted = ::granted,
                onEnable = onEnable,
                footer = if (group.title == "Spending tracker") {
                    { SetupLinkRow(label = "Run guided setup", onClick = onOpenSpendWizard) }
                } else {
                    null
                },
            )
            Spacer(Modifier.height(12.dp))
        }

        Spacer(Modifier.height(12.dp))

        // Re-run welcome flow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(FtwTheme.colors.primaryShade)
                .clickable { onRerunOnboarding() }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            FtwText(
                text = "Re-run welcome flow",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            FtwText(
                text = "Open →",
                style = FtwTheme.typography.textSmallBold,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        Spacer(Modifier.height(64.dp))
    }
}

@Composable
private fun SetupSectionPanel(
    group: SetupGroup,
    granted: (Capability) -> Boolean,
    onEnable: (Capability) -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    val enabled = group.items.count { granted(it.capability) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FtwTheme.colors.primaryShade)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = group.title.uppercase(),
                style = FtwTheme.typography.textSmallBold,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            FtwText(
                text = "$enabled/${group.items.size}",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
            )
        }
        group.items.forEachIndexed { index, item ->
            if (index > 0) RowDivider()
            SetupRow(
                label = item.label,
                description = item.description,
                granted = granted(item.capability),
                onClick = { onEnable(item.capability) },
            )
        }
        if (footer != null) {
            RowDivider()
            footer()
        }
    }
}

@Composable
private fun RowDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(FtwTheme.colors.primaryShadeDark),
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
                alpha = if (granted) 0.6f else 1f,
            )
            Spacer(Modifier.height(2.dp))
            FtwText(
                text = description,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                alpha = if (granted) 0.5f else 0.7f,
            )
        }
        Spacer(Modifier.padding(horizontal = 8.dp))
        // Fade the status swap so a fresh grant lands softly on return.
        AnimatedContent(
            targetState = granted,
            label = "setup_row_status",
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(140)) },
        ) { isGranted ->
            FtwText(
                text = if (isGranted) "✓" else "Enable",
                style = FtwTheme.typography.textSmallBold,
                alpha = if (isGranted) 0.6f else 1f,
            )
        }
    }
}

@Composable
private fun SetupLinkRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            FtwText(
                text = label,
                style = FtwTheme.typography.textSmall,
            )
            Spacer(Modifier.height(2.dp))
            FtwText(
                text = "Walks the sync folder and these grants in order, one at a time.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                alpha = 0.7f,
            )
        }
        Spacer(Modifier.padding(horizontal = 8.dp))
        FtwText(
            text = "→",
            style = FtwTheme.typography.textSmallBold,
        )
    }
}
