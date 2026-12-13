package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.offers.OfferFilter
import com.vkpdeveloper.ftw.offers.OffersToday
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus

@Composable
fun OffersPage(prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val access = PermissionStatus.Capability.NOTIFICATION_LISTENER
    var granted by remember { mutableStateOf(PermissionStatus.isGranted(context, prefs, access)) }
    var enabled by remember { mutableStateOf(prefs.offersFilterEnabled) }
    // Set while the user is off granting notification access, so the switch
    // turns on when they come back with it.
    var waitingForAccess by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = PermissionStatus.isGranted(context, prefs, access)
        if (waitingForAccess && granted) {
            prefs.offersFilterEnabled = true
            enabled = true
        }
        waitingForAccess = false
    }
    val today by remember { OffersToday.entries(context) }.collectAsStateWithLifecycle()

    SettingsPage(title = "Quiet promotions", onBack = onBack) {
        SettingsCard {
            SwitchRow(
                "Hold offers and sales",
                enabled && granted,
                subtitle = "Takes sale and offer notifications out of the shade and lists them below. Tap one there to hold or show it.",
            ) { on ->
                when {
                    !on -> {
                        prefs.offersFilterEnabled = false
                        enabled = false
                        OffersToday.clear(context)
                    }
                    granted -> {
                        prefs.offersFilterEnabled = true
                        enabled = true
                    }
                    else -> {
                        waitingForAccess = true
                        onEnable(access, "To hold offers and sales, CalmOS needs to see your notifications as they arrive.")
                    }
                }
            }
        }
        SettingsCard(label = "Today") {
            if (today.isEmpty()) {
                SettingsItem(title = "Nothing yet", titleColor = dimColor())
            }
            today.forEach { entry ->
                val title = entry.notice.title.ifBlank { entry.notice.text }
                val canOpen = OffersToday.intent(entry.key) != null
                SettingsItem(
                    title = "${entry.appLabel}: $title",
                    onClick = { OfferFilter.correct(context, entry) },
                ) {
                    if (entry.held && canOpen) {
                        Spacer(Modifier.width(12.dp))
                        PillButton("Open") {
                            if (!OfferFilter.open(entry)) context.showToast("Can't open this one")
                        }
                    }
                    TrailingValue(if (entry.held) "Held" else "Shown")
                }
            }
        }
    }
}
