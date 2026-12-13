package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Process
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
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
 * [apps] as [appSwitchItems] lists them: this user's apps, [selected] first,
 * ordered once per app list load so rows don't jump while toggling. Null
 * while the list loads.
 */
@Composable
internal fun rememberSwitchApps(
    apps: List<AppModel>?,
    selected: Set<String>,
    exclude: Set<String> = emptySet(),
): List<AppModel>? = remember(apps) {
    apps?.filter { it.user == Process.myUserHandle() && it.appPackage !in exclude }
        ?.distinctBy { it.appPackage }
        ?.sortedBy { it.appPackage !in selected }
}

/**
 * Picks apps with a switch each, for per-app lists like paused apps and app
 * lock, as lazy rows of one card. [checked] can differ from [selected] when a
 * change is still pending. [subtitle] runs inside its own row, so state it
 * reads only recomposes that row.
 */
internal fun LazyListScope.appSwitchItems(
    apps: List<AppModel>?,
    selected: Set<String>,
    onToggle: (AppModel) -> Unit,
    checked: (String) -> Boolean = { it in selected },
    subtitle: @Composable (String) -> String? = { null },
) {
    if (apps == null) {
        item(key = "loading") { SettingsNote("Loading apps") }
        return
    }
    settingsCardItems(apps, key = { it.appPackage }, label = "Apps") { app ->
        val isSelected = app.appPackage in selected
        SettingsItem(
            title = app.appLabel,
            modifier = Modifier.switchSemantics(checked(app.appPackage)),
            subtitle = subtitle(app.appPackage),
            titleColor = if (isSelected) FtwTheme.colors.primary else dimColor(),
            onClick = { onToggle(app) },
        ) {
            Spacer(Modifier.width(12.dp))
            FtwSwitch(checked = checked(app.appPackage), onCheckedChange = null)
        }
    }
}
