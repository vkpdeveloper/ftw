package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.onboarding.AccessibilityOffSheet
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.pausedapps.PausedAppGate
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import kotlinx.coroutines.delay

private val WAIT_CHOICES = listOf(1, 5, 10, 15, 30, 60)
private val OPEN_CHOICES = listOf(1, 5, 15, 30, 60, 120)

@Composable
fun PausedAppsPage(viewModel: MainViewModel, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PausedAppsStore(context).also { it.applyDueChanges() } }
    var paused by remember { mutableStateOf(store.packages) }
    var waitMinutes by remember { mutableIntStateOf(store.waitMinutes) }
    var openMinutes by remember { mutableIntStateOf(store.openMinutes) }
    var pendingWait by remember { mutableStateOf(store.pendingWaitMinutes()) }
    var pendingOpen by remember { mutableStateOf(store.pendingOpenMinutes()) }
    // Ticks once a second so countdowns stay live.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            store.applyDueChanges()
            paused = store.packages
            waitMinutes = store.waitMinutes
            openMinutes = store.openMinutes
            pendingWait = store.pendingWaitMinutes()
            pendingOpen = store.pendingOpenMinutes()
            tick++
        }
    }
    var serviceOn by remember { mutableStateOf(isAccessServiceEnabled(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) serviceOn = isAccessServiceEnabled(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val apps = rememberAppList(viewModel)
    var turnOff by remember { mutableStateOf(false) }
    if (turnOff) AccessibilityOffSheet(onDismiss = { turnOff = false })

    SettingsPage(title = "Paused apps", onBack = onBack) {
        SettingsNote("Opening a paused app starts a wait. After it, the app stays open for a while, then locks again. Unpausing waits too.")
        SettingsCard {
            ChoiceRow(
                title = "Wait",
                options = WAIT_CHOICES.map { m -> if (m == pendingWait) "$m min (after this wait)" else "$m min" },
                selected = WAIT_CHOICES.indexOf(waitMinutes).coerceAtLeast(0),
                onSelect = {
                    store.requestWaitMinutes(WAIT_CHOICES[it])
                    waitMinutes = store.waitMinutes
                    pendingWait = store.pendingWaitMinutes()
                },
            )
            ChoiceRow(
                title = "Then open for",
                options = OPEN_CHOICES.map { m -> if (m == pendingOpen) "$m min (after this wait)" else "$m min" },
                selected = OPEN_CHOICES.indexOf(openMinutes).coerceAtLeast(0),
                onSelect = {
                    store.requestOpenMinutes(OPEN_CHOICES[it])
                    openMinutes = store.openMinutes
                    pendingOpen = store.pendingOpenMinutes()
                },
            )
            if (serviceOn) {
                NavRow("Block other ways in", value = "On", onClick = { turnOff = true })
            } else {
                ActionRow(
                    "Block other ways in",
                    "Turn on",
                    subtitle = "Also pause opens from notifications, recents and the Play Store",
                    onClick = {
                        onEnable(
                            PermissionStatus.Capability.ACCESSIBILITY,
                            "To pause apps opened from notifications, recents or the Play Store, ftw needs to see which app comes up.",
                        )
                    },
                )
            }
        }

        AppSwitchCard(
            apps = apps,
            selected = paused,
            onToggle = { app ->
                when {
                    app.appPackage !in paused -> store.pause(app.appPackage)
                    store.unpauseRemaining(app.appPackage) != null -> store.cancelUnpause(app.appPackage)
                    else -> store.requestUnpause(app.appPackage)
                }
                paused = store.packages
                tick++
            },
            // A pending unpause still counts as paused, but its switch shows off.
            checked = { it in paused && store.unpauseRemaining(it) == null },
            subtitle = { pkg ->
                // Read while the rows compose, so the statuses re-render every second.
                @Suppress("UNUSED_EXPRESSION") tick
                if (pkg in paused) status(store, pkg) else null
            },
        )
    }
}

private fun status(store: PausedAppsStore, packageName: String): String? {
    store.unpauseRemaining(packageName)?.let { return "Unpauses in ${minutesSeconds(it)}" }
    return when (val st = store.state(packageName)) {
        is PausedAppGate.State.Waiting -> "Opens in ${minutesSeconds(st.remainingMillis)}"
        is PausedAppGate.State.Unlocked -> "Open for ${minutesSeconds(st.untilMillis - System.currentTimeMillis())}"
        PausedAppGate.State.Locked -> null
    }
}

private fun minutesSeconds(millis: Long): String {
    val totalSeconds = (millis + 999) / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
