package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.wellbeing.PurposeRules
import com.vkpdeveloper.ftw.wellbeing.WhatForStore

@Composable
fun WellbeingPage(prefs: Prefs, onBack: () -> Unit, onOpen: (SettingsPane) -> Unit) {
    val config = remember { prefs.lifeConfig }
    SettingsPage(title = "Wellbeing", onBack = onBack) {
        SettingsCard {
            NavRow("Ask what for", value = countOrOff(config.whatForApps.size)) { onOpen(SettingsPane.WHAT_FOR) }
            NavRow("Still on purpose?", value = countOrOff(config.purposeCheck.size)) { onOpen(SettingsPane.PURPOSE) }
        }
    }
}

private fun countOrOff(count: Int) = when (count) {
    0 -> "Off"
    1 -> "1 app"
    else -> "$count apps"
}

@Composable
fun WhatForPage(viewModel: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { WhatForStore(context) }
    var picked by remember { mutableStateOf(store.apps.toSet()) }
    val apps = rememberAppList(viewModel)
    SettingsPage(title = "Ask what for", onBack = onBack) {
        SettingsNote("Opening these from ftw asks what for first. Any answer opens the app.")
        AppSwitchCard(
            apps = apps,
            selected = picked,
            onToggle = { app ->
                store.setAsked(app.appPackage, app.appPackage !in picked)
                picked = store.apps.toSet()
            },
        )
    }
}

@Composable
fun PurposePage(viewModel: MainViewModel, prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    var checks by remember { mutableStateOf(prefs.lifeConfig.purposeCheck) }
    var serviceOn by remember { mutableStateOf(isAccessServiceEnabled(context)) }
    var overlayOn by remember { mutableStateOf(PermissionStatus.isOverlayGranted(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceOn = isAccessServiceEnabled(context)
        overlayOn = PermissionStatus.isOverlayGranted(context)
    }
    fun save(next: Map<String, Int>) {
        prefs.lifeConfig = prefs.lifeConfig.copy(purposeCheck = next)
        checks = next
    }
    val apps = rememberAppList(viewModel)
    val labels = remember(apps) { apps.orEmpty().associate { it.appPackage to it.appLabel } }
    val choices = PurposeRules.MINUTE_CHOICES

    SettingsPage(title = "Still on purpose?", onBack = onBack) {
        if (!serviceOn || !overlayOn) {
            SettingsCard {
                if (!serviceOn) {
                    ActionRow("See which app is open", "Turn on") {
                        onEnable(
                            PermissionStatus.Capability.ACCESSIBILITY,
                            "To ask after a while in an app, ftw needs to see which app is open. It reads app names only.",
                        )
                    }
                }
                if (!overlayOn) {
                    ActionRow("Show over other apps", "Turn on") {
                        onEnable(PermissionStatus.Capability.OVERLAY, "The question shows as a small line over the app.")
                    }
                }
            }
        }
        if (checks.isNotEmpty()) {
            SettingsCard(label = "Ask after") {
                checks.toSortedMap().forEach { (pkg, minutes) ->
                    ChoiceRow(
                        title = labels[pkg] ?: pkg,
                        options = listOf("Off") + choices.map { "$it min" },
                        selected = choices.indexOf(minutes) + 1,
                        onSelect = { index -> save(if (index == 0) checks - pkg else checks + (pkg to choices[index - 1])) },
                    )
                }
            }
        }
        AppSwitchCard(
            apps = apps,
            selected = emptySet(),
            exclude = checks.keys,
            onToggle = { app -> save(checks + (app.appPackage to PurposeRules.DEFAULT_MINUTES)) },
        )
    }
}
