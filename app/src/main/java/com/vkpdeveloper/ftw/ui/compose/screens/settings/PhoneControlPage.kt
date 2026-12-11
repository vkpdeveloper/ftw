package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkControl
import com.vkpdeveloper.ftw.link.PhoneControlService
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard

/** The row on Settings > Computers: Off, On, or what is still missing. */
fun phoneControlValue(context: android.content.Context): String = when {
    !LinkControl.switchedOn(context) -> "Off"
    !PhoneControlService.enabledInSettings(context) -> "Needs access"
    else -> "On"
}

/**
 * Settings > Computers > Control from computers. The first visit is the
 * disclosure Google Play asks for before the accessibility service: what it
 * does, what it never does, and Accept or Decline. Nothing changes until the
 * person accepts; after that, the switch here turns it on and off.
 */
@Composable
fun PhoneControlPage(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    var consent by remember { mutableStateOf(prefs.companionControlConsent) }
    var on by remember { mutableStateOf(prefs.companionControl) }
    var serviceOn by remember { mutableStateOf(PhoneControlService.enabledInSettings(context)) }
    val connected by PhoneControlService.connected.collectAsStateWithLifecycle()
    val name = context.getString(R.string.app_name)

    // Android connects the service a moment after its switch goes on, often after this page is back.
    LaunchedEffect(connected) {
        serviceOn = PhoneControlService.enabledInSettings(context)
        on = prefs.companionControl
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceOn = PhoneControlService.enabledInSettings(context)
        on = prefs.companionControl
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ PermissionFlowGuard.end() }, 3_000)
        Link.featuresChanged()
    }

    fun openAccessibility() {
        PermissionFlowGuard.begin()
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        runCatching { context.startActivity(intent) }
    }

    fun turnOn() {
        prefs.companionControl = true
        on = true
        Link.featuresChanged()
        if (!PhoneControlService.enabledInSettings(context)) openAccessibility()
    }

    if (!consent) {
        SettingsPage(title = "Control from computers", onBack = onBack) {
            SettingsCard(label = "Before you turn this on") {
                DisclosureLines(name)
            }
            Spacer(Modifier.height(16.dp))
            SolidButton("Accept and turn on") {
                prefs.companionControlConsent = true
                consent = true
                turnOn()
            }
            Spacer(Modifier.height(8.dp))
            GhostButton("Decline", onClick = onBack)
            SettingsNote("Decline keeps the phone screen on your computer view only. You can come back here any time.")
        }
        return
    }

    SettingsPage(title = "Control from computers", onBack = onBack) {
        SettingsCard {
            SwitchRow("Control from computers", on && serviceOn, subtitle = if (on && !serviceOn) "Turn on $name's Control from computers in Android's accessibility settings" else null) { value ->
                if (value) {
                    turnOn()
                } else {
                    LinkControl.turnOff(context)
                    on = false
                }
            }
            if (on && !serviceOn) ActionRow("Accessibility settings", "Open") { openAccessibility() }
        }
        SettingsNote(
            "Each time a computer wants the phone's screen, this phone asks first: Show only, or Show and let it " +
                "control. Show only is picked unless you choose control. Then click, drag, scroll and type in that " +
                "window on the computer. A red pill at the top of the screen shows while a computer can control the " +
                "phone; tap it to stop.",
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            SettingsNote("Typing from the computer's keyboard needs Android 13 or newer. Taps and swipes work here.")
        }
        restrictedHint(name)?.let { SettingsNote(it) }
        SettingsCard(label = "What it does") {
            DisclosureLines(name)
        }
        Spacer(Modifier.height(8.dp))
        GhostButton("Withdraw consent") {
            LinkControl.turnOff(context)
            prefs.companionControlConsent = false
            on = false
            consent = false
        }
    }
}

@Composable
private fun DisclosureLines(name: String) {
    SettingsNote(
        "$name uses Android's Accessibility API (an accessibility service named Control from computers) to let a " +
            "computer you paired tap, swipe, scroll, type, press back, home and recents, open notifications and quick " +
            "settings, change the volume and lock this phone. It never works while the phone is locked.",
    )
    SettingsNote(
        "It only replays what you do with the mouse and keyboard on that computer, and only during a screen share " +
            "where you chose, on this phone, to let that computer control it. Every share asks again, and Show only is " +
            "the default. It never acts on its own and never reads what is on your screen.",
    )
    SettingsNote(
        "The picture of your screen goes straight to your own computer over your Wi-Fi or Tailscale, encrypted. " +
            "Nothing is collected, stored or sent to us or anyone else.",
    )
    SettingsNote("Stop any time: tap the red pill on the phone, end the screen share, or turn this off here.")
}

/** Android 13+ greys out the accessibility switch for apps installed outside a store. */
private fun restrictedHint(name: String): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        "Switch greyed out in Android's settings? Open App info for $name, tap ⋮, choose Allow restricted settings, then try again."
    } else {
        null
    }
