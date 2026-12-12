package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSwitch

private data class SetupItem(val capability: Capability, val title: String, val why: String)

private val SETUP_GROUPS = listOf(
    "Basics" to listOf(
        SetupItem(Capability.DEFAULT_LAUNCHER, "Home app", "CalmOS only takes over the home button when it's your default home app."),
        SetupItem(
            Capability.FINANCE_FOLDER,
            "Your own folder",
            "Keep config, habits and money files in a folder you pick, so Syncthing, Dropbox or anything else can sync them.",
        ),
        SetupItem(Capability.POST_NOTIFICATIONS, "Notifications", "For habit, budget and subscription reminders."),
    ),
    "Search" to listOf(
        SetupItem(Capability.CONTACTS, "Contacts", "Type a name in search to find people."),
        SetupItem(Capability.CALL_PHONE, "Calls", "Tap a contact to call straight away, no dialer in between."),
    ),
    "Spending tracker" to listOf(
        SetupItem(Capability.SMS, "Bank SMS", "When a bank SMS arrives, CalmOS reads the amount and merchant and asks for a category."),
        SetupItem(Capability.NOTIFICATION_LISTENER, "Bank notifications", "For banks that only send a notification instead of an SMS."),
        SetupItem(Capability.OVERLAY, "Show over apps", "Lets the category pop-up appear over whatever app you're in."),
        SetupItem(Capability.BATTERY_OPTIMIZATION, "Run in background", "Stops Android putting CalmOS to sleep, so no payment is missed."),
    ),
    "Gestures" to listOf(
        SetupItem(Capability.ACCESSIBILITY, "Double-tap to lock", "Double-tap empty space on home to lock the phone."),
    ),
)

/** Everything Setup counts, for the "N of M" on the Settings page. */
val SETUP_CAPABILITIES: List<Capability> = SETUP_GROUPS.flatMap { (_, items) -> items.map { it.capability } }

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
 * ftw wants it, so nobody grants something blind.
 */
@Composable
private fun SetupRow(item: SetupItem, granted: Boolean, onEnable: EnableCapability) {
    var open by rememberSaveable(item.capability) { mutableStateOf(false) }
    SettingsItem(
        title = item.title,
        subtitle = if (open) item.why else null,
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
    onShowTour: () -> Unit,
) {
    val granted = rememberGrantCheck(prefs)
    val on = SETUP_CAPABILITIES.count(granted)
    SettingsPage(title = "Setup", onBack = onBack) {
        // Glass: the note already lines up with the rows, so no extra inset.
        val inset = if (isGlass) 0.dp else 4.dp
        Column(Modifier.padding(start = inset, end = inset, bottom = 18.dp)) {
            SettingsNote("$on of ${SETUP_CAPABILITIES.size} on. Nothing here is required. Tap a row to see what it's for.")
            Spacer(Modifier.height(10.dp))
            ProgressBar(on / SETUP_CAPABILITIES.size.toFloat(), height = 6.dp)
        }
        SETUP_GROUPS.forEach { (label, items) ->
            SettingsCard(label = label) {
                items.forEach { SetupRow(it, granted(it.capability), onEnable) }
            }
        }
        SettingsCard {
            NavRow("Show the tour again", onClick = onShowTour)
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
            TRACKER_ITEMS.forEach { SetupRow(it, granted(it.capability), onEnable) }
        }
        Spacer(Modifier.height(18.dp))
        SolidButton("Done", onClick = onDone)
    }
}
