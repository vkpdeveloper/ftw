package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.AgentPointer
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.widgets.WidgetsLab

/**
 * Settings > Labs: experiments, each off until turned on here. Widgets, and
 * in the full build Show pointer ([AgentPointer]), which phone control needs.
 */
@Composable
fun LabsPage(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    WidgetsLab.ensureLoaded(context)
    val widgetsOn by WidgetsLab.enabled.collectAsStateWithLifecycle()
    val placedWidgets by WidgetsLab.placements.collectAsStateWithLifecycle()
    var confirmWidgetsOff by remember { mutableStateOf(false) }
    var pointerOn by remember { mutableStateOf(prefs.agentPointer) }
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
            }
        }
    }
}

/** How many Labs experiments are on, for the row on Settings' first page. */
internal fun labsValue(prefs: Prefs, widgetsOn: Boolean): String {
    val on = listOf(widgetsOn, BuildConfig.PHONE_SYNC_FULL && prefs.agentPointer).count { it }
    return if (on == 0) "Off" else "$on on"
}
