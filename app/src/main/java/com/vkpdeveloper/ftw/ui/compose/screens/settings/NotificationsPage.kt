package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.notifications.DndHiding
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.otp.ShowCodesRow
import com.vkpdeveloper.ftw.profiles.ProfileStore

/**
 * Settings > Notifications: every rule about notifications in one place.
 * Quiet rules and sign-in codes are set here; computers and profiles keep
 * their own pages, linked from here.
 */
@Composable
fun NotificationsPage(
    prefs: Prefs,
    onEnable: EnableCapability,
    onBack: () -> Unit,
    onOpen: (SettingsPane) -> Unit,
) {
    val context = LocalContext.current
    val offersOn = remember {
        prefs.offersFilterEnabled && PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.NOTIFICATION_LISTENER)
    }
    SettingsPage(title = "Notifications", onBack = onBack) {
        SettingsCard(label = "Quiet") {
            if (Build.VERSION.SDK_INT >= DndHiding.MIN_SDK) {
                NeedsAccessSwitchRow(
                    "Hide notifications during Do Not Disturb",
                    prefs,
                    initial = prefs.hideNotificationsDuringDnd,
                    save = { prefs.hideNotificationsDuringDnd = it },
                    needs = listOf(
                        PermissionStatus.Capability.NOTIFICATION_LISTENER to
                            "To hide notifications during Do Not Disturb, CalmOS needs to see them arrive.",
                    ),
                    onEnable = onEnable,
                )
                NeedsAccessSwitchRow(
                    "Show notifications only in the shade",
                    prefs,
                    initial = prefs.notificationsOnlyInShade,
                    save = { prefs.notificationsOnlyInShade = it },
                    needs = listOf(
                        PermissionStatus.Capability.NOTIFICATION_LISTENER to
                            "To keep notifications for the shade, CalmOS needs to see them arrive.",
                        PermissionStatus.Capability.ACCESSIBILITY to
                            "To show notifications when you pull down the shade, CalmOS needs to see when it opens.",
                    ),
                    onEnable = onEnable,
                )
            }
            NavRow(
                "Quiet promotions",
                value = if (offersOn) "On" else "Off",
                subtitle = "Keeps sale and offer notifications out of the shade",
            ) { onOpen(SettingsPane.OFFERS) }
        }
        SettingsCard(label = "From texts") {
            ShowCodesRow(prefs, onEnable, subtitle = "Reads codes from texts. Shows them at the top of home with Copy.")
        }
        SettingsCard(label = "On computers") {
            NavRow(
                "Show on computers",
                value = if (prefs.companionEnabled && prefs.companionNotifications) "On" else "Off",
            ) { onOpen(SettingsPane.COMPUTERS) }
        }
        SettingsCard(label = "Per profile") {
            NavRow("Profiles", value = ProfileStore.active(context).name) { onOpen(SettingsPane.PROFILES) }
        }
        SettingsNote("Each profile sets whether the dock has a Notifications view, and whether it lists all apps or only your home apps.")
    }
}

/**
 * A switch that only works with [needs] granted. Turning it on without them
 * sends the user to grant the first one missing, each with its reason, and
 * coming back finishes turning it on once all are there.
 */
@Composable
internal fun NeedsAccessSwitchRow(
    title: String,
    prefs: Prefs,
    initial: Boolean,
    save: (Boolean) -> Unit,
    needs: List<Pair<PermissionStatus.Capability, String>>,
    onEnable: EnableCapability,
) {
    val context = LocalContext.current
    fun missing() = needs.firstOrNull { (capability, _) -> !PermissionStatus.isGranted(context, prefs, capability) }
    var granted by remember { mutableStateOf(missing() == null) }
    var on by remember { mutableStateOf(initial) }
    // Set while the user is off granting access, so coming back finishes turning it on.
    var waitingForAccess by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = missing() == null
        if (waitingForAccess && granted) {
            save(true)
            on = true
        }
        waitingForAccess = false
    }
    SwitchRow(title, on && granted) { turnOn ->
        val need = missing()
        if (turnOn && need != null) {
            waitingForAccess = true
            onEnable(need.first, need.second)
        } else {
            save(turnOn)
            on = turnOn
        }
    }
}
