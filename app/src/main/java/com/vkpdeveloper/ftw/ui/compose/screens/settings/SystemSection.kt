package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.launch

@Composable
fun SystemScreen(
    prefs: Prefs,
    viewModel: MainViewModel,
    hiddenAppCount: Int,
    onOpenHiddenApps: () -> Unit,
    onOpenPausedApps: () -> Unit,
) {
    var systemExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        HiddenSubScreenTitleSpace("System")

        SystemSection(
            expanded = systemExpanded,
            onToggle = { systemExpanded = !systemExpanded },
            prefs = prefs,
            viewModel = viewModel,
            hiddenAppCount = hiddenAppCount,
            onOpenHiddenApps = onOpenHiddenApps,
            onOpenPausedApps = onOpenPausedApps,
        )

        Spacer(Modifier.height(64.dp))
    }
}

@Composable
fun SystemSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
    hiddenAppCount: Int,
    onOpenHiddenApps: () -> Unit,
    onOpenPausedApps: () -> Unit,
) {
    val context = LocalContext.current
    val pausedAppCount = remember { PausedAppsStore(context).packages.size }
    val scope = rememberCoroutineScope()
    val privacyMode = LocalPrivacyMode.current
    var moneyLogStatus by remember {
        mutableStateOf(if (FtwRoot.isCustom(context)) "Custom" else "Internal")
    }
    // The picker is a translucent proxy activity that finishes without a
    // result, so watch for it finishing rather than for a lifecycle event:
    // this screen stays visible underneath and its ON_RESUME never re-fires.
    val rootPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        moneyLogStatus = if (FtwRoot.isCustom(context)) "Custom" else "Internal"
    }
    var privacyStatus by remember {
        mutableStateOf(context.getString(if (prefs.privacyMode) R.string.on else R.string.off))
    }
    var tipsStatus by remember {
        mutableStateOf(context.getString(if (prefs.tipsEnabled) R.string.on else R.string.off))
    }

    AccordionSection(title = "System", expanded = expanded, onToggle = onToggle) {
        // Setup hub moved to a top-level row in the settings main menu.

        SettingsRow(
            label = "Hidden apps",
            value = if (hiddenAppCount == 1) "1 app" else "$hiddenAppCount apps",
            onClick = onOpenHiddenApps,
        )

        SettingsRow(
            label = "Paused apps",
            value = if (pausedAppCount == 1) "1 app" else "$pausedAppCount apps",
            onClick = onOpenPausedApps,
        )

        // Root. Internal app storage until the user points it at a folder of
        // their own; the picker activity does the move.
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    rootPicker.launch(
                        Intent(context, com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity::class.java)
                    )
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Root", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = moneyLogStatus, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Refresh config
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    scope.launch {
                        val config = AppConfigStore.refresh(context)
                        if (config == null) {
                            context.showToast("config.json not found")
                            return@launch
                        }
                        context.showToast("Config reloaded")
                        (context as? Activity)?.recreate()
                    }
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Refresh config", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Run", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Pull — make on-disk files the source of truth: reload config.json
        // into Prefs/registries, then import habit.json into Room (reverse of
        // the normal Room→file mirror), so hand-edited/synced files win.
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    scope.launch {
                        AppConfigStore.refresh(context)
                        val ok = com.vkpdeveloper.ftw.habits.HabitsRepository(context).importFromDisk()
                        context.showToast(if (ok) "Pulled from disk" else "habit.json not found")
                        (context as? Activity)?.recreate()
                    }
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Pull", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Run", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Privacy toggle
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    prefs.privacyMode = !prefs.privacyMode
                    privacyMode.value = prefs.privacyMode
                    privacyStatus = context.getString(if (prefs.privacyMode) R.string.on else R.string.off)
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Privacy", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = privacyStatus, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Daily tip toggle. Re-enables the once-a-day launcher tip dialog
        // after the user opted out via "Don't show again". Mirrored to
        // config.json by AppConfigStore.
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    prefs.tipsEnabled = !prefs.tipsEnabled
                    tipsStatus = context.getString(if (prefs.tipsEnabled) R.string.on else R.string.off)
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Daily tip", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = tipsStatus, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
    }
}
