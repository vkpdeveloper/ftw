package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.AgentPointer
import com.vkpdeveloper.ftw.link.BackgroundRules
import com.vkpdeveloper.ftw.link.DevDisplay
import com.vkpdeveloper.ftw.link.DevDisplayRules
import com.vkpdeveloper.ftw.link.DevInspector
import com.vkpdeveloper.ftw.link.DevMode
import com.vkpdeveloper.ftw.link.DevShell
import com.vkpdeveloper.ftw.link.DevShellPairing
import com.vkpdeveloper.ftw.link.DevSwitches
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwLazySheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.widgets.WidgetsLab

/**
 * Settings > Labs: experiments, each off until turned on here. Widgets, and
 * in the full build Show pointer ([AgentPointer]), which phone control needs,
 * and Dev Mode ([DevMode]) for AI agents testing the apps they build.
 */
@Composable
fun LabsPage(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    WidgetsLab.ensureLoaded(context)
    val widgetsOn by WidgetsLab.enabled.collectAsStateWithLifecycle()
    val placedWidgets by WidgetsLab.placements.collectAsStateWithLifecycle()
    var confirmWidgetsOff by remember { mutableStateOf(false) }
    var pointerOn by remember { mutableStateOf(prefs.agentPointer) }
    var backgroundOn by remember { mutableStateOf(prefs.backgroundRuns) }
    if (confirmWidgetsOff) {
        val count = placedWidgets.size
        FtwSheet(onDismiss = { confirmWidgetsOff = false }, title = "Turn off widgets?") {
            SheetText(if (count == 1) "The widget you placed is removed." else "The $count widgets you placed are removed.")
            PopupButtons(
                ghost = "Keep",
                solid = "Turn off",
                danger = true,
                onGhost = { confirmWidgetsOff = false },
            ) {
                confirmWidgetsOff = false
                WidgetsLab.setEnabled(context, false)
            }
        }
    }
    SettingsPage(title = "Labs", onBack = onBack) {
        SettingsNote("Experiments we're still trying out. Each stays off until you turn it on, and may change or go away.")
        SettingsCard {
            // Off removes every placed widget at once, so it asks first when any are placed.
            SwitchRow("Widgets", widgetsOn, subtitle = "Place widgets on your home screen.") { on ->
                if (!on && placedWidgets.isNotEmpty()) confirmWidgetsOff = true
                else WidgetsLab.setEnabled(context, on)
            }
            if (BuildConfig.PHONE_SYNC_FULL) {
                SwitchRow(
                    "Show pointer",
                    pointerOn,
                    subtitle = "While an AI agent uses your phone, a small pointer shows where it taps, swipes and types. It never takes your touches.",
                ) { on ->
                    prefs.agentPointer = on
                    pointerOn = on
                    AgentPointer.settingChanged(context)
                }
                SwitchRow(
                    "Background runs",
                    backgroundOn,
                    subtitle = if (Build.VERSION.SDK_INT >= BackgroundRules.MIN_SDK) {
                        "When you tell an AI agent to do something in the background, it works on a hidden screen of its own, in any app but payment apps, so you keep using your phone. Needs Dev Mode's debugging lane below. Apps that block screenshots, or won't run off your screen, may not work there, and the keyboard can still pop up on your screen."
                    } else {
                        "Needs Android 12 or later."
                    },
                ) { on ->
                    prefs.backgroundRuns = on
                    backgroundOn = on
                    DevDisplay.backgroundChanged(context)
                }
            }
        }
        if (BuildConfig.PHONE_SYNC_FULL) DevModeCard(prefs)
    }
}

/**
 * Dev Mode: agents install the apps they build, test them and get a report
 * back, over any route. The debugging lane is its extra, paired once here.
 */
@Composable
private fun DevModeCard(prefs: Prefs) {
    val context = LocalContext.current
    var devOn by remember { mutableStateOf(prefs.devMode) }
    var shellOn by remember { mutableStateOf(prefs.devShell) }
    var displayOn by remember { mutableStateOf(prefs.devDisplay) }
    var multiOn by remember { mutableStateOf(prefs.devMultiDisplay) }
    var apps by remember { mutableStateOf(prefs.devApps) }
    var lane by remember { mutableStateOf(DevShell.state(context)) }
    var adding by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        apps = prefs.devApps
        lane = DevShell.state(context)
    }
    fun changed() {
        DevMode.settingChanged(context)
        lane = DevShell.state(context)
    }
    if (adding) {
        AddTestAppSheet(context, apps, onDismiss = { adding = false }) { pkg ->
            apps = DevMode.updateTestApps(context) { it + pkg }
            adding = false
        }
    }
    SettingsCard(label = "Dev Mode") {
        SwitchRow(
            "Dev Mode",
            devOn,
            subtitle = "AI agents on computers you allowed can install the apps they build, without a tap, then test them and report back with screenshots, logs and crashes. Works over the relay, Wi-Fi and Tailscale.",
        ) { on ->
            prefs.devMode = on
            devOn = on
            changed()
        }
        if (devOn) {
            SwitchRow(
                "Debugging lane",
                shellOn,
                subtitle = "Extra: CalmOS uses Wireless debugging itself, so installs need no screen at all and agents can read logs and run test commands on test apps. Needs Android 12+ and Wi-Fi. CalmOS keeps Wireless debugging on.",
            ) { on ->
                prefs.devShell = on
                shellOn = on
                changed()
            }
            if (shellOn) {
                val (state, why) = lane
                when (state) {
                    "unpaired" -> ActionRow("Pair with Wireless debugging", "Pair", subtitle = "Once. Developer options opens; tap Wireless debugging, then Pair device with pairing code, and type the code in CalmOS's notification.") {
                        if (!DevShellPairing.start(context)) {
                            android.widget.Toast.makeText(context, "Turn on CalmOS's notifications first: the pairing code is typed in one.", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                    "unsupported" -> ValueRow("Debugging lane", "Android 12+", subtitle = why)
                    else -> ActionRow(
                        if (state == "connected") "Lane connected" else "Lane paired",
                        "Forget",
                        subtitle = why,
                    ) {
                        // Test switches go back first, while the lane can still put them back.
                        DevSwitches.restoreThenForget(context) {
                            if (!DevShell.unpair(context)) {
                                android.widget.Toast.makeText(context, "CalmOS couldn't delete its debugging key. Press Forget again.", android.widget.Toast.LENGTH_LONG).show()
                            }
                            lane = DevShell.state(context)
                        }
                    }
                }
                if (state == "paired" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ActionRow("Wireless debugging", "Open", subtitle = "Developer options, where Wireless debugging is turned on.") {
                        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
            if (DevDisplay.supported()) {
                SwitchRow(
                    "Test display",
                    displayOn,
                    subtitle = "Agents can test apps on a hidden screen of their own, so you keep using your phone. Android only lets apps open there through the debugging lane or the computer's USB cable; without either, tests run on your screen. The keyboard and the app's notifications still show on your screen.",
                ) { on ->
                    prefs.devDisplay = on
                    displayOn = on
                    changed()
                }
                if (displayOn) {
                    SwitchRow(
                        "Multi test display",
                        multiOn,
                        subtitle = "Each agent's test run gets a hidden screen of its own, up to ${DevDisplayRules.MAX} at once, so several agents can test different apps side by side. Off, one run at a time uses it. Each one uses about ${DevDisplay.memoryMb(context)} MB for its picture, plus the app's own memory.",
                    ) { on ->
                        prefs.devMultiDisplay = on
                        multiOn = on
                        changed()
                    }
                }
            } else {
                ValueRow("Test display", "Android 11+", subtitle = DevDisplay.TOO_OLD)
            }
            ActionRow(
                "Inspect test apps",
                "Start",
                subtitle = "Outlines a test app's elements on top of it, with each one's id, words and size, and lists accessibility problems such as unlabelled buttons and small tap targets. Only over test apps; it never takes your touches, and turns off after 10 minutes without changes.",
            ) { DevInspector.start(context) }
        }
    }
    if (devOn) {
        SettingsCard(label = "Test apps") {
            if (apps.isEmpty()) {
                SettingsNote("Apps an agent installs with Dev Mode join here. Its test commands only ever act on these apps.")
            }
            for (pkg in apps.sorted()) {
                ActionRow(DevModeLabel.of(context, pkg), "Remove", subtitle = pkg) {
                    apps = DevMode.updateTestApps(context) { it - pkg }
                }
            }
            AddRow("Add an installed app") { adding = true }
        }
    }
    // Also with Dev Mode off while a switch couldn't be put back, so Restore stays at hand.
    DevSwitchesCard(prefs, devOn)
    if (devOn) DevRecordingsCard()
}

@Composable
private fun AddTestAppSheet(context: Context, chosen: Set<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val rows = remember {
        @Suppress("DEPRECATION")
        context.packageManager.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != context.packageName && it.packageName !in chosen }
            .map { it.packageName to context.packageManager.getApplicationLabel(it).toString() }
            .sortedBy { it.second.lowercase() }
    }
    FtwLazySheet(onDismiss = onDismiss, title = "Add a test app") {
        item(key = "note") { SheetText("Dev Mode's commands can clear, stop, start and read the logs of test apps. Pick only apps you build or test.") }
        items(rows, key = { it.first }) { (pkg, label) ->
            OptionLine(label, selected = false, sub = pkg) { onPick(pkg) }
        }
    }
}

private object DevModeLabel {
    fun of(context: Context, pkg: String): String = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}

/** How many Labs experiments are on, for the row on Settings' first page. */
internal fun labsValue(prefs: Prefs, widgetsOn: Boolean): String {
    val on = listOf(widgetsOn, BuildConfig.PHONE_SYNC_FULL && prefs.agentPointer, BuildConfig.PHONE_SYNC_FULL && prefs.devMode).count { it }
    return if (on == 0) "Off" else "$on on"
}
