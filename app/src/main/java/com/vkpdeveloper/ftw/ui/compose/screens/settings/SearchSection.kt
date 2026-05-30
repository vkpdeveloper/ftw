package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.config.SearchConfig
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.getAppsList
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun SearchScreen(
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    var searchExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        FtwText(text = "Search", style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(20.dp))

        SearchSection(
            expanded = searchExpanded,
            onToggle = { searchExpanded = !searchExpanded },
            prefs = prefs,
            viewModel = viewModel,
        )

        Spacer(Modifier.height(64.dp))
    }
}

@Composable
fun SearchSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    val context = LocalContext.current
    var shortcutsEnabled by remember { mutableStateOf(prefs.drawerShortcutsEnabled) }
    var showScopeSelector by remember { mutableStateOf(false) }
    var shortcutScope by remember { mutableStateOf(prefs.drawerShortcutScope) }
    var showAppPicker by remember { mutableStateOf(false) }
    var selectionVersion by remember { mutableStateOf(0) }
    val availableApps = remember { mutableStateListOf<AppModel>() }

    LaunchedEffect(prefs) {
        availableApps.clear()
        availableApps.addAll(
            getAppsList(
                context = context,
                prefs = prefs,
                includeRegularApps = true,
                includeHiddenApps = false,
            ).filter { AppActionHelper.isShortcutPackageSupported(it.appPackage) }
                .distinctBy { it.appPackage }
                .sortedBy { it.appLabel.lowercase() }
        )
    }

    AccordionSection(
        title = context.getString(R.string.search),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    prefs.drawerShortcutsEnabled = !prefs.drawerShortcutsEnabled
                    shortcutsEnabled = prefs.drawerShortcutsEnabled
                }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.drawer_shortcuts),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = context.getString(if (shortcutsEnabled) R.string.on else R.string.off),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    showScopeSelector = !showScopeSelector
                    showAppPicker = false
                }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.shortcut_app_scope),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = if (shortcutScope == SearchConfig.SHORTCUT_SCOPE_SELECTED) {
                    context.getString(R.string.selected_apps)
                } else {
                    context.getString(R.string.all_apps)
                },
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showScopeSelector) {
            OptionSelector(
                options = listOf(
                    context.getString(R.string.all_apps),
                    context.getString(R.string.selected_apps),
                ),
                onSelect = { idx ->
                    prefs.drawerShortcutScope = if (idx == 0) {
                        SearchConfig.SHORTCUT_SCOPE_ALL
                    } else {
                        SearchConfig.SHORTCUT_SCOPE_SELECTED
                    }
                    shortcutScope = prefs.drawerShortcutScope
                    showScopeSelector = false
                },
            )
        }

        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    showAppPicker = !showAppPicker
                    showScopeSelector = false
                }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.shortcut_apps),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = shortcutAppsSummary(context, prefs, shortcutScope, selectionVersion),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showAppPicker) {
            ShortcutAppsPicker(
                apps = availableApps,
                prefs = prefs,
                onChanged = {
                    selectionVersion += 1
                    viewModel.getAppList()
                },
            )
        }
    }
}

@Composable
private fun ShortcutAppsPicker(
    apps: List<AppModel>,
    prefs: Prefs,
    onChanged: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .height(320.dp)
            .padding(top = 8.dp)
    ) {
        items(apps, key = { it.appPackage }) { app ->
            var allowed by remember { mutableStateOf(prefs.isDrawerShortcutAllowed(app.appPackage)) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        allowed = !allowed
                        prefs.setDrawerShortcutAllowed(app.appPackage, allowed)
                        onChanged()
                    }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FtwText(
                    text = app.appLabel,
                    style = FtwTheme.typography.textSmall,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                FtwText(
                    text = if (allowed) "On" else "Off",
                    style = FtwTheme.typography.textSmallBold,
                )
            }
        }
    }
}

private fun shortcutAppsSummary(
    context: android.content.Context,
    prefs: Prefs,
    shortcutScope: String,
    selectionVersion: Int,
): String {
    return when (shortcutScope) {
        SearchConfig.SHORTCUT_SCOPE_SELECTED -> {
            val count = prefs.drawerShortcutEnabledPackages.size
            if (count == 0) context.getString(R.string.none_selected) else context.getString(R.string.apps_count, count)
        }

        else -> {
            val count = prefs.drawerShortcutDisabledPackages.size
            if (count == 0) context.getString(R.string.all_apps) else context.getString(R.string.apps_hidden_count, count)
        }
    }
}
