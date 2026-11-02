package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Process
import android.provider.Settings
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
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.pausedapps.PausedAppGate
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSwitch
import kotlinx.coroutines.delay

private val WAIT_CHOICES = listOf(1, 5, 10, 15, 30, 60)
private val OPEN_CHOICES = listOf(1, 5, 15, 30, 60, 120)

@Composable
fun PausedAppsPage(viewModel: MainViewModel, onBack: () -> Unit) {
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
    var apps by remember { mutableStateOf(viewModel.appList.value) }
    DisposableEffect(viewModel) {
        val observer = androidx.lifecycle.Observer<List<AppModel>?> { apps = it }
        viewModel.appList.observe(lifecycleOwner, observer)
        onDispose { viewModel.appList.removeObserver(observer) }
    }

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
            val openSettings = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            if (serviceOn) {
                NavRow("Block other ways in", value = "On", onClick = openSettings)
            } else {
                ActionRow(
                    "Block other ways in",
                    "Turn on",
                    subtitle = "Also pause opens from notifications, recents and the Play Store",
                    onClick = openSettings,
                )
            }
        }

        // Paused apps first, ordered once per app list load so rows don't
        // jump while toggling.
        val list = remember(apps) {
            apps?.filter { it.user == Process.myUserHandle() }
                ?.distinctBy { it.appPackage }
                ?.sortedBy { it.appPackage !in store.packages }
        }
        if (list == null) {
            SettingsNote("Loading apps")
        } else {
            SettingsCard(label = "Apps") {
                list.forEach { app ->
                    val isPaused = app.appPackage in paused
                    // Read so the status re-renders every second.
                    @Suppress("UNUSED_EXPRESSION") tick
                    val unpauseIn = if (isPaused) store.unpauseRemaining(app.appPackage) else null
                    val status = when {
                        unpauseIn != null -> "Unpauses in ${minutesSeconds(unpauseIn)}"
                        !isPaused -> null
                        else -> when (val st = store.state(app.appPackage)) {
                            is PausedAppGate.State.Waiting -> "Opens in ${minutesSeconds(st.remainingMillis)}"
                            is PausedAppGate.State.Unlocked -> "Open for ${minutesSeconds(st.untilMillis - System.currentTimeMillis())}"
                            PausedAppGate.State.Locked -> null
                        }
                    }
                    SettingsItem(
                        title = app.appLabel,
                        subtitle = status,
                        titleColor = if (isPaused) FtwTheme.colors.primary else dimColor(),
                        onClick = {
                            when {
                                !isPaused -> store.pause(app.appPackage)
                                unpauseIn != null -> store.cancelUnpause(app.appPackage)
                                else -> store.requestUnpause(app.appPackage)
                            }
                            paused = store.packages
                            tick++
                        },
                    ) {
                        // A pending unpause still counts as paused.
                        FtwSwitch(checked = isPaused && unpauseIn == null, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

private fun minutesSeconds(millis: Long): String {
    val totalSeconds = (millis + 999) / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
