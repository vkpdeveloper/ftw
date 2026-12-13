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
import kotlinx.coroutines.launch

@Composable
fun SystemPage(
    prefs: Prefs,
    applyLoadedLock: (loaded: AppConfig?, then: () -> Unit) -> Unit,
    onEnable: EnableCapability,
    onBack: () -> Unit,
    onOpenPausedApps: () -> Unit,
    onOpenAppLock: () -> Unit,
    onRebuildMoney: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pausedCount = remember { PausedAppsStore(context).packages.size }
    val appLockOn = remember { prefs.appLockEnabled && AppLock.hasScreenLock(context) }
    var customRoot by remember { mutableStateOf(FtwRoot.isCustom(context)) }
    // The picker is a translucent proxy activity, so this page never sees
    // ON_RESUME. Read the root again when the picker finishes.
    val rootPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        customRoot = FtwRoot.isCustom(context)
    }
    var tips by remember { mutableStateOf(prefs.tipsEnabled) }
    var shareUsage by remember { mutableStateOf(prefs.shareUsage) }

    SettingsPage(title = "System", onBack = onBack) {
        SettingsCard {
            SwitchRow("Daily tip", tips) {
                prefs.tipsEnabled = it
                tips = it
            }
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
            SwitchRow(
                "Share anonymous usage",
                shareUsage,
                subtitle = "Which features you use, never what you type, your apps, contacts, messages or money",
            ) {
                // Analytics watches this pref: off stops sending at once.
                prefs.shareUsage = it
                shareUsage = it
            }
        }
        SettingsCard(label = "Apps") {
            NavRow("Paused apps", value = if (pausedCount == 1) "1 app" else "$pausedCount apps", onClick = onOpenPausedApps)
            NavRow("App lock", value = if (appLockOn) "On" else "Off", onClick = onOpenAppLock)
        }
        SettingsCard(label = "Files") {
            NavRow(
                "Folder",
                value = if (customRoot) "Your folder" else "Inside the app",
                subtitle = "Where config, habits and money files live",
            ) {
                rootPicker.launch(Intent(context, MoneyLogDirectoryPickerActivity::class.java))
            }
            ActionRow("Load from files", "Load", subtitle = "Files win over what's in the app") {
                scope.launch {
                    val loaded = AppConfigStore.refresh(context)
                    val ok = HabitsRepository(context).importFromDisk()
                    context.showToast(if (ok) "Loaded from files" else "Loaded from files. No habits file found, so habit check-ins were not imported.")
                    applyLoadedLock(loaded) { (context as? Activity)?.recreate() }
                }
            }
            ActionRow("Rebuild from files", "Rebuild", subtitle = "Reads every money file again") {
                onRebuildMoney()
                context.showToast("Rebuilding")
            }
        }
    }
}

/**
 * A switch that only works with [needs] granted. Turning it on without them
 * sends the user to grant the first one missing, each with its reason, and
 * coming back finishes turning it on once all are there.
 */
@Composable
private fun NeedsAccessSwitchRow(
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
