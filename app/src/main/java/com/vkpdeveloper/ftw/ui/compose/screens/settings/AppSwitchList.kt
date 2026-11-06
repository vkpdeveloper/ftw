package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Process
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSwitch

/** The drawer's app list, null until it has loaded. Callers ask for it with `viewModel.getAppList()`. */
@Composable
internal fun rememberAppList(viewModel: MainViewModel): List<AppModel>? {
    var apps by remember { mutableStateOf(viewModel.appList.value) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = Observer<List<AppModel>?> { apps = it }
        viewModel.appList.observe(lifecycleOwner, observer)
        onDispose { viewModel.appList.removeObserver(observer) }
    }
    return apps
}

/**
 * Picks apps with a switch each, for per-app lists like paused apps and app
 * lock. Apps in [selected] come first, ordered once per app list load so
 * rows don't jump while toggling. [checked] can differ from [selected] when a
 * change is still pending.
 */
@Composable
internal fun AppSwitchCard(
    apps: List<AppModel>?,
    selected: Set<String>,
    onToggle: (AppModel) -> Unit,
    exclude: Set<String> = emptySet(),
    checked: (String) -> Boolean = { it in selected },
    subtitle: (String) -> String? = { null },
    label: String = "Apps",
) {
    val list = remember(apps) {
        apps?.filter { it.user == Process.myUserHandle() && it.appPackage !in exclude }
            ?.distinctBy { it.appPackage }
            ?.sortedBy { it.appPackage !in selected }
    }
    if (list == null) {
        SettingsNote("Loading apps")
        return
    }
    SettingsCard(label = label) {
        list.forEach { app ->
            val isSelected = app.appPackage in selected
            SettingsItem(
                title = app.appLabel,
                subtitle = subtitle(app.appPackage),
                titleColor = if (isSelected) FtwTheme.colors.primary else dimColor(),
                onClick = { onToggle(app) },
            ) {
                Spacer(Modifier.width(12.dp))
                FtwSwitch(checked = checked(app.appPackage), onCheckedChange = null)
            }
        }
    }
}
