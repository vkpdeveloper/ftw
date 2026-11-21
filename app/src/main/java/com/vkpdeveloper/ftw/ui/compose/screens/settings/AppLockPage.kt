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
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.applock.AppLockChanges
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus

private const val LOCK_WHY = "App lock needs it to see a locked app open from recents, notifications or other apps."

/**
 * Settings > System > App lock. Only reachable through a successful prompt.
 * Every switch here goes through [changes], which asks again each time and
 * writes nothing unless the prompt succeeds.
 *
 * The accessibility service lets App lock see locked apps opened from
 * anywhere other than the drawer, so turning on without it goes to grant it.
 */
@Composable
fun AppLockPage(
    viewModel: MainViewModel,
    prefs: Prefs,
    changes: AppLockChanges,
    onEnable: EnableCapability,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val access = PermissionStatus.Capability.ACCESSIBILITY
    var enabled by remember { mutableStateOf(prefs.appLockEnabled) }
    var locked by remember { mutableStateOf(prefs.appLockPackages) }
    var serviceOn by remember { mutableStateOf(isAccessServiceEnabled(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceOn = isAccessServiceEnabled(context)
    }
    val alwaysOpen = remember { AppLock.alwaysOpen(context) }
    val apps = rememberSwitchApps(rememberAppList(viewModel), selected = locked, exclude = alwaysOpen)

    LazySettingsPage(title = "App lock", onBack = onBack) {
        item(key = "switches") {
            SettingsCard {
                SwitchRow("Lock apps", enabled) { on ->
                    changes.ask(if (on) "Turn on App lock" else "Turn off App lock") {
                        prefs.appLockEnabled = on
                        enabled = on
                        if (on && !serviceOn) onEnable(access, LOCK_WHY)
                    }
                }
                // Without the service the drawer still locks, but other ways in
                // don't until it's on.
                if (enabled && !serviceOn) {
                    ActionRow("Lock other ways in", "Turn on", subtitle = "Recents, notifications and other apps") {
                        onEnable(access, LOCK_WHY)
                    }
                }
            }
        }
        appSwitchItems(
            apps = apps,
            selected = locked,
            onToggle = { app ->
                val pkg = app.appPackage
                val lock = pkg !in locked
                changes.ask(if (lock) "Lock ${app.appLabel}" else "Stop locking ${app.appLabel}") {
                    val live = prefs.appLockPackages
                    locked = if (lock) live + pkg else live - pkg
                    prefs.appLockPackages = locked
                }
            },
        )
    }
}
