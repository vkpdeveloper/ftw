package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.config.SearchConfig
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.getAppsList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SCOPES = listOf(
    "All apps" to SearchConfig.SHORTCUT_SCOPE_ALL,
    "Apps I pick" to SearchConfig.SHORTCUT_SCOPE_SELECTED,
)

@Composable
fun SearchPage(prefs: Prefs, viewModel: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(prefs.drawerShortcutsEnabled) }
    var scope by remember { mutableStateOf(prefs.drawerShortcutScope) }
    val apps by produceState(emptyList<AppModel>()) {
        value = withContext(Dispatchers.IO) {
            getAppsList(context)
                .filter { AppActionHelper.isShortcutPackageSupported(it.appPackage) }
                .distinctBy { it.appPackage }
                .sortedBy { it.appLabel.lowercase() }
        }
    }

    // Apps that differ from the scope's default come first: picked ones under
    // "Apps I pick", hidden ones under "All apps". Ordered once per scope so
    // rows don't jump while toggling.
    val ordered = remember(apps, scope) {
        val picking = scope == SearchConfig.SHORTCUT_SCOPE_SELECTED
        apps.sortedBy { prefs.isDrawerShortcutAllowed(it.appPackage) != picking }
    }

    SettingsPage(title = "Search", onBack = onBack) {
        SettingsCard {
            SwitchRow("App shortcuts", enabled, subtitle = "Show actions like \"new message\" in results") {
                prefs.drawerShortcutsEnabled = it
                enabled = it
            }
            AnimatedVisibility(visible = enabled) {
                ChoiceRow(
                    title = "Shortcuts from",
                    options = SCOPES.map { it.first },
                    selected = SCOPES.indexOfFirst { it.second == scope }.coerceAtLeast(0),
                    onSelect = {
                        prefs.drawerShortcutScope = SCOPES[it].second
                        scope = prefs.drawerShortcutScope
                    },
                )
            }
        }
        AnimatedVisibility(visible = enabled && apps.isNotEmpty()) {
            Column {
                // Keyed on scope: the same switch means "hidden" under all
                // apps and "picked" under apps I pick.
                SettingsCard(label = "Apps") {
                    ordered.forEach { app ->
                        key(app.appPackage) {
                            var allowed by remember(scope) { mutableStateOf(prefs.isDrawerShortcutAllowed(app.appPackage)) }
                            SwitchRow(app.appLabel, allowed) {
                                prefs.setDrawerShortcutAllowed(app.appPackage, it)
                                allowed = it
                                viewModel.getAppList()
                            }
                        }
                    }
                }
            }
        }
    }
}
