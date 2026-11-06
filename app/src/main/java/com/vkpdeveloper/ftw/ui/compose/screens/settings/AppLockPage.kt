package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus

private const val NEEDS_SCREEN_LOCK = "Set a screen lock or fingerprint first"
private const val LOCK_WHY = "App lock needs it to see a locked app open from recents, notifications or other apps."

/**
 * Settings > System > App lock. Turning it on needs a fingerprint or screen
 * lock to check against, and the accessibility service to see locked apps
 * opened from anywhere other than the drawer.
 *
 * Turning it off or unlocking an app goes through [confirmFirst]. Turning
 * it on and locking more apps never ask.
 */
@Composable
fun AppLockPage(
    viewModel: MainViewModel,
    prefs: Prefs,
    confirmFirst: (() -> Unit) -> Unit,
    onEnable: EnableCapability,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val access = PermissionStatus.Capability.ACCESSIBILITY
    var enabled by remember { mutableStateOf(prefs.appLockEnabled) }
    var locked by remember { mutableStateOf(prefs.appLockPackages) }
    var serviceOn by remember { mutableStateOf(isAccessServiceEnabled(context)) }
    var canUnlock by remember { mutableStateOf(AppLock.canAuthenticate(context)) }
    // Set while the user is off granting accessibility, so the switch turns
    // on when they come back with it.
    var waitingForAccess by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceOn = isAccessServiceEnabled(context)
        canUnlock = AppLock.canAuthenticate(context)
        if (waitingForAccess && serviceOn && canUnlock) {
            prefs.appLockEnabled = true
            enabled = true
        }
        waitingForAccess = false
    }
    val alwaysOpen = remember { AppLock.alwaysOpen(context) }
    val apps = rememberAppList(viewModel)

    SettingsPage(title = "App lock", onBack = onBack) {
        SettingsCard {
            SwitchRow(
                "Lock apps",
                enabled && canUnlock,
                subtitle = if (canUnlock) null else NEEDS_SCREEN_LOCK,
            ) { on ->
                when {
                    !on -> confirmFirst {
                        prefs.appLockEnabled = false
                        enabled = false
                    }
                    !canUnlock -> context.showToast(NEEDS_SCREEN_LOCK)
                    !serviceOn -> {
                        waitingForAccess = true
                        onEnable(access, LOCK_WHY)
                    }
                    else -> {
                        prefs.appLockEnabled = true
                        enabled = true
                    }
                }
            }
            // The service was turned off after app lock was: the drawer still
            // locks, but other ways in don't until it's back.
            if (enabled && canUnlock && !serviceOn) {
                ActionRow("Lock other ways in", "Turn on", subtitle = "Recents, notifications and other apps") {
                    onEnable(access, LOCK_WHY)
                }
            }
        }
        AppSwitchCard(
            apps = apps,
            selected = locked,
            exclude = alwaysOpen,
            onToggle = { app ->
                val pkg = app.appPackage
                if (pkg in locked) {
                    confirmFirst {
                        locked = locked - pkg
                        prefs.appLockPackages = locked
                    }
                } else {
                    locked = locked + pkg
                    prefs.appLockPackages = locked
                }
            },
        )
    }
}
