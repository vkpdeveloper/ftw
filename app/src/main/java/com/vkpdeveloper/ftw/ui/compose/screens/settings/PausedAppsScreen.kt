package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.pausedapps.PausedAppGate
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

private val WAIT_CHOICES = listOf(1, 5, 10, 15, 30, 60)
private val OPEN_CHOICES = listOf(1, 5, 15, 30, 60, 120)

@Composable
fun PausedAppsScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val store = remember { PausedAppsStore(context).also { it.applyDueChanges() } }
    var paused by remember { mutableStateOf(store.packages) }
    var waitMinutes by remember { mutableIntStateOf(store.waitMinutes) }
    var openMinutes by remember { mutableIntStateOf(store.openMinutes) }
    var pendingWait by remember { mutableStateOf(store.pendingWaitMinutes()) }
    var pendingOpen by remember { mutableStateOf(store.pendingOpenMinutes()) }
    // Ticks once a second so pending unpause countdowns stay live.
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

    // Re-check the accessibility toggle when the user comes back from system settings.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) serviceOn = isAccessServiceEnabled(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var apps by remember { mutableStateOf<List<AppModel>?>(viewModel.appList.value) }
    DisposableEffect(viewModel) {
        val observer = androidx.lifecycle.Observer<List<AppModel>?> { apps = it }
        viewModel.appList.observe(lifecycleOwner, observer)
        onDispose { viewModel.appList.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 35.dp, bottom = 28.dp),
    ) {
        FtwText(
            text = "Paused apps",
            style = FtwTheme.typography.textLarge,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        FtwText(
            text = "Opening one starts a wait. It opens only after the wait, then locks again after the open time. Applies from any door: search, Play Store, recents. Unpausing always waits. While a timer runs, a shorter wait or a longer open time waits too.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(20.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val current = pendingWait ?: waitMinutes
                    val next = WAIT_CHOICES[(WAIT_CHOICES.indexOf(current) + 1).mod(WAIT_CHOICES.size)]
                    store.requestWaitMinutes(next)
                    waitMinutes = store.waitMinutes
                    pendingWait = store.pendingWaitMinutes()
                }
                .padding(horizontal = 28.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(text = "Wait", style = FtwTheme.typography.textSmall)
            FtwText(
                text = pendingWait?.let { "$waitMinutes min, then $it" } ?: "$waitMinutes min",
                style = FtwTheme.typography.textSmallBold,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val current = pendingOpen ?: openMinutes
                    val next = OPEN_CHOICES[(OPEN_CHOICES.indexOf(current) + 1).mod(OPEN_CHOICES.size)]
                    store.requestOpenMinutes(next)
                    openMinutes = store.openMinutes
                    pendingOpen = store.pendingOpenMinutes()
                }
                .padding(horizontal = 28.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(text = "Then open for", style = FtwTheme.typography.textSmall)
            FtwText(
                text = pendingOpen?.let { "$openMinutes min, then $it" } ?: "$openMinutes min",
                style = FtwTheme.typography.textSmallBold,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                .padding(horizontal = 28.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(text = "Close other doors", style = FtwTheme.typography.textSmall)
            FtwText(
                text = if (serviceOn) "On" else "Turn on",
                style = FtwTheme.typography.textSmallBold,
                color = if (serviceOn) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
            )
        }
        if (!serviceOn) {
            FtwText(
                text = "Needs the ftw accessibility service. Without it, only opens from the launcher wait.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(24.dp))

        val list = apps
        when {
            list == null -> FtwText(
                text = "Loading...",
                style = FtwTheme.typography.textLarge,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(
                    items = list.filter { it.user == Process.myUserHandle() }.distinctBy { it.appPackage },
                    key = { it.appPackage },
                ) { app ->
                    val isPaused = app.appPackage in paused
                    val unpauseRemaining = if (isPaused) store.unpauseRemaining(app.appPackage) else null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                when {
                                    !isPaused -> store.pause(app.appPackage)
                                    unpauseRemaining != null -> store.cancelUnpause(app.appPackage)
                                    else -> store.requestUnpause(app.appPackage)
                                }
                                paused = store.packages
                                tick++
                            }
                            .padding(horizontal = 28.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FtwText(
                            text = app.appLabel,
                            style = FtwTheme.typography.textMedium,
                            color = if (isPaused) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                            maxLines = 1,
                        )
                        // tick is read so the label re-renders each second.
                        @Suppress("UNUSED_EXPRESSION") tick
                        val status = when {
                            unpauseRemaining != null -> "Unpauses in ${formatMinutesSeconds(unpauseRemaining)}"
                            !isPaused -> null
                            else -> when (val st = store.state(app.appPackage)) {
                                is PausedAppGate.State.Waiting -> "Opens in ${formatMinutesSeconds(st.remainingMillis)}"
                                is PausedAppGate.State.Unlocked -> "Open for ${formatMinutesSeconds(st.untilMillis - System.currentTimeMillis())}"
                                PausedAppGate.State.Locked -> "Paused"
                            }
                        }
                        if (status != null) {
                            FtwText(
                                text = status,
                                style = FtwTheme.typography.textSmallBold,
                                color = if (status == "Paused") FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatMinutesSeconds(millis: Long): String {
    val totalSeconds = (millis + 999) / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
