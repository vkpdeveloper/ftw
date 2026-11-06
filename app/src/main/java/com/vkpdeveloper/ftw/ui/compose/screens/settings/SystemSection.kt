package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.notifications.DndHiding
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.actions.ActionsSettings
import kotlinx.coroutines.launch

@Composable
fun SystemPage(
    prefs: Prefs,
    applyLoadedLock: (loaded: AppConfig?, then: () -> Unit) -> Unit,
    onEnable: EnableCapability,
    onBack: () -> Unit,
    onOpenPausedApps: () -> Unit,
    onOpenAppLock: () -> Unit,
    onOpenLetThrough: () -> Unit,
    onOpenBatches: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val privacyMode = LocalPrivacyMode.current
    val pausedCount = remember { PausedAppsStore(context).packages.size }
    val appLockOn = remember { prefs.appLockEnabled && AppLock.hasScreenLock(context) }
    var customRoot by remember { mutableStateOf(FtwRoot.isCustom(context)) }
    // The picker is a translucent proxy activity, so this page never sees
    // ON_RESUME. Read the root again when the picker finishes.
    val rootPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        customRoot = FtwRoot.isCustom(context)
    }
    var privacy by remember { mutableStateOf(prefs.privacyMode) }
    var tips by remember { mutableStateOf(prefs.tipsEnabled) }

    SettingsPage(title = "System", onBack = onBack) {
        SettingsCard {
            NavRow("Paused apps", value = if (pausedCount == 1) "1 app" else "$pausedCount apps", onClick = onOpenPausedApps)
            NavRow("App lock", value = if (appLockOn) "On" else "Off", onClick = onOpenAppLock)
            SwitchRow("Hide amounts", privacy, subtitle = "Blur money values until you tap them") {
                prefs.privacyMode = it
                privacyMode.value = it
                privacy = it
            }
            SwitchRow("Daily tip", tips) {
                prefs.tipsEnabled = it
                tips = it
            }
            if (Build.VERSION.SDK_INT >= DndHiding.MIN_SDK) HideDuringDndRow(prefs, onEnable)
            NavRow(
                "Let important things through",
                value = if (remember { ActionsSettings(context).config.letImportantThrough }) "On" else "Off",
                onClick = onOpenLetThrough,
            )
            NavRow(
                "Deliver in batches",
                value = remember { ActionsSettings(context).config.batchTimes }.joinToString(", ").ifEmpty { "Off" },
                onClick = onOpenBatches,
            )
        }
        SettingsCard(label = "Files") {
            NavRow(
                "Folder",
                value = if (customRoot) "Your folder" else "Inside the app",
                subtitle = "Where config, habits and money files live",
            ) {
                rootPicker.launch(Intent(context, MoneyLogDirectoryPickerActivity::class.java))
            }
            ActionRow("Reload config", "Reload", subtitle = "Read config.json again") {
                scope.launch {
                    val loaded = AppConfigStore.refresh(context)
                    if (loaded == null) {
                        context.showToast("config.json not found")
                        return@launch
                    }
                    context.showToast("Config reloaded")
                    applyLoadedLock(loaded) { (context as? Activity)?.recreate() }
                }
            }
            ActionRow("Load from files", "Load", subtitle = "Files win over what's in the app") {
                scope.launch {
                    val loaded = AppConfigStore.refresh(context)
                    val ok = HabitsRepository(context).importFromDisk()
                    context.showToast(if (ok) "Loaded from files" else "habit.json not found")
                    applyLoadedLock(loaded) { (context as? Activity)?.recreate() }
                }
            }
        }
    }
}

/** Needs notification access; turning it on without that sends the user to grant it first. */
@Composable
private fun HideDuringDndRow(prefs: Prefs, onEnable: EnableCapability) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(PermissionStatus.isNotificationListenerEnabled(context)) }
    var hide by remember { mutableStateOf(prefs.hideNotificationsDuringDnd) }
    // Set while the user is off granting access, so coming back finishes turning it on.
    var waitingForAccess by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = PermissionStatus.isNotificationListenerEnabled(context)
        if (waitingForAccess && access) {
            prefs.hideNotificationsDuringDnd = true
            hide = true
        }
        waitingForAccess = false
    }
    SwitchRow("Hide notifications during Do Not Disturb", hide && access) { on ->
        if (on && !access) {
            waitingForAccess = true
            onEnable(
                PermissionStatus.Capability.NOTIFICATION_LISTENER,
                "To hide notifications during Do Not Disturb, ftw needs to see them arrive.",
            )
        } else {
            prefs.hideNotificationsDuringDnd = on
            hide = on
        }
    }
}
