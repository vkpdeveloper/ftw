package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSwitch

/**
 * One Android grant: [title] names the grant, [usedBy] names what needs it
 * (always shown), and [why] is shown when the row is tapped.
 */
private data class SetupItem(val capability: Capability, val title: String, val usedBy: String, val why: String)

/** Settings > Permissions, grouped by the feature that needs each grant. */
private val SETUP_GROUPS = listOf(
    "Home" to listOf(
        SetupItem(
            Capability.DEFAULT_LAUNCHER,
            "Home app",
            "Used by the home button",
            "CalmOS only takes over the home button when it's your default home app.",
        ),
        SetupItem(
            Capability.ACCESSIBILITY,
            "Accessibility access",
            "Used by Double-tap to lock, Paused apps, App lock and deep mode",
            "Double-tap empty space on home to lock the phone, and keep paused or locked apps closed.",
        ),
    ),
    "Search" to listOf(
        SetupItem(Capability.CONTACTS, "Contacts", "Used by Find people in search", "Type a name in search to find people."),
        SetupItem(Capability.CALL_PHONE, "Phone calls", "Used by calling from search", "Tap a contact to call straight away, no dialer in between."),
    ),
    "Spending tracker" to listOf(
        SetupItem(
            Capability.SMS,
            "Bank SMS",
            "Used by the spending tracker and sign-in codes",
            "When a bank SMS arrives, CalmOS reads the amount and merchant and asks for a category.",
        ),
        SetupItem(
            Capability.NOTIFICATION_LISTENER,
            "Notification access",
            "Used by the spending tracker, Notifications and home lines",
            "For banks that only send a notification instead of an SMS.",
        ),
        SetupItem(
            Capability.OVERLAY,
            "Show over apps",
            "Used by the spending pop-up and sign-in codes",
            "Lets the category pop-up appear over whatever app you're in.",
        ),
        SetupItem(
            Capability.BATTERY_OPTIMIZATION,
            "Run in background",
            "Used by the spending tracker",
            "Stops Android putting CalmOS to sleep, so no payment is missed.",
        ),
    ),
    "Reminders" to listOf(
        SetupItem(
            Capability.POST_NOTIFICATIONS,
            "Notifications",
            "Used by habit, budget and subscription reminders",
            "For habit, budget and subscription reminders.",
        ),
    ),
)

private val TRACKER_ITEMS = SETUP_GROUPS.first { it.first == "Spending tracker" }.second

/** Re-reads grants when the user comes back from a system settings page. */
@Composable
private fun rememberGrantCheck(prefs: Prefs): (Capability) -> Boolean {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    return { capability ->
        @Suppress("UNUSED_EXPRESSION") tick
        PermissionStatus.isGranted(context, prefs, capability)
    }
}

/**
 * On: a switch. Off: a "Turn on" button. Tapping the row itself shows why
 * ftw wants it, so nobody grants something blind. [showUsedBy] is off on a
 * page that is already about the one feature.
 */
@Composable
private fun SetupRow(item: SetupItem, granted: Boolean, onEnable: EnableCapability, showUsedBy: Boolean = true) {
    var open by rememberSaveable(item.capability) { mutableStateOf(false) }
    SettingsItem(
        title = item.title,
        subtitle = if (open) item.why else item.usedBy.takeIf { showUsedBy },
        onClick = { open = !open },
    ) {
        Spacer(Modifier.width(12.dp))
        if (granted) {
            FtwSwitch(checked = true, onCheckedChange = null)
        } else {
            PillButton("Turn on") { onEnable(item.capability, item.why) }
        }
    }
}

@Composable
fun SetupPage(
    prefs: Prefs,
    onEnable: EnableCapability,
    onBack: () -> Unit,
) {
    val granted = rememberGrantCheck(prefs)
    SettingsPage(title = "Permissions", onBack = onBack) {
        SettingsNote("Nothing here is required. Each grant only matters for the features it names. Tap a row to see what it's for.")
        SETUP_GROUPS.forEach { (label, items) ->
            SettingsCard(label = label) {
                items.forEach { SetupRow(it, granted(it.capability), onEnable) }
            }
        }
    }
}

/** Just the spending tracker grants, opened from Finance and onboarding. */
@Composable
fun SpendTrackerSetupPage(prefs: Prefs, onEnable: EnableCapability, onDone: () -> Unit) {
    val granted = rememberGrantCheck(prefs)
    SettingsPage(title = "Spending tracker", onBack = onDone) {
        SettingsNote("CalmOS reads payment SMS and bank notifications on your phone to log what you spend. Nothing leaves your phone.")
        Spacer(Modifier.height(14.dp))
        SettingsCard {
            TRACKER_ITEMS.forEach { SetupRow(it, granted(it.capability), onEnable, showUsedBy = false) }
        }
        Spacer(Modifier.height(18.dp))
        SolidButton("Done", onClick = onDone)
    }
}
