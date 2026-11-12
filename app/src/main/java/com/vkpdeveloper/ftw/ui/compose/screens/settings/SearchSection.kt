package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.config.SearchConfig
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.getAppsList
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ranker.SearchHits
import com.vkpdeveloper.ftw.ranker.UsageSnapshot
import com.vkpdeveloper.ftw.ranker.UsageStore
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SCOPES = listOf(
    "All apps" to SearchConfig.SHORTCUT_SCOPE_ALL,
    "Apps I pick" to SearchConfig.SHORTCUT_SCOPE_SELECTED,
)

@Composable
fun SearchPage(prefs: Prefs, viewModel: MainViewModel, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    var contactsOn by remember { mutableStateOf(PermissionStatus.isGranted(context, prefs, Capability.CONTACTS)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        contactsOn = PermissionStatus.isGranted(context, prefs, Capability.CONTACTS)
    }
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

    var keyboard by remember { mutableStateOf(prefs.autoShowKeyboard) }
    var off by remember { mutableStateOf(prefs.searchTypesOff) }
    val setOn = { type: SearchType, on: Boolean ->
        off = if (on) off - type else off + type
        prefs.searchTypesOff = off
    }
    // AI chats only exist in search while AI is on; its own switch lives in AI.
    val aiOn = prefs.chatGptEnabled

    val coroutines = rememberCoroutineScope()
    var learns by remember { mutableStateOf(prefs.searchLearns) }
    var suggests by remember { mutableStateOf(prefs.searchSuggests) }
    var usageAccess by remember { mutableStateOf(PermissionStatus.isUsageStatsGranted(context)) }
    var countsAll by remember { mutableStateOf(prefs.searchCountsAllOpens) }
    // Turned on while usage access was missing: finished once the user is back with it.
    var countAfterAccess by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var forgets by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        usageAccess = PermissionStatus.isUsageStatsGranted(context)
        if (countAfterAccess && usageAccess) {
            prefs.searchCountsAllOpens = true
            countsAll = true
        }
        countAfterAccess = false
    }

    LazySettingsPage(title = "Search", onBack = onBack) {
        item(key = "keyboard") {
            SettingsCard {
                SwitchRow("Keyboard opens with search", keyboard) { on ->
                    // Turning it off the first time explains what changes.
                    if (!on && !prefs.keyboardMessageShown) {
                        viewModel.showDialog.postValue(Constants.Dialog.KEYBOARD)
                        prefs.keyboardMessageShown = true
                    }
                    prefs.autoShowKeyboard = on
                    keyboard = on
                }
            }
        }
        item(key = "search_in") {
            SettingsCard(label = "Search in") {
                SearchType.entries.filter { it.inResults }.forEach { type ->
                    when {
                        // Without the contacts grant there is nothing to switch off yet.
                        type == SearchType.PEOPLE && !contactsOn -> ActionRow(type.label, "Turn on") {
                            onEnable(Capability.CONTACTS, "Type a name in search to find people.")
                        }
                        type == SearchType.AI_CHATS && !aiOn -> Unit
                        else -> SwitchRow(type.label, type !in off) { setOn(type, it) }
                    }
                }
            }
        }
        item(key = "learning") {
            SettingsCard {
                SwitchRow("Learn from what I open", learns) {
                    prefs.searchLearns = it
                    learns = it
                }
                AnimatedVisibility(visible = learns) {
                    SwitchRow("Suggest before I type", suggests) {
                        prefs.searchSuggests = it
                        suggests = it
                    }
                }
                AnimatedVisibility(visible = learns) {
                    SwitchRow("Count apps opened elsewhere", countsAll && usageAccess) { on ->
                        when {
                            !on -> {
                                prefs.searchCountsAllOpens = false
                                countsAll = false
                            }
                            usageAccess -> {
                                prefs.searchCountsAllOpens = true
                                countsAll = true
                            }
                            else -> {
                                countAfterAccess = true
                                onEnable(
                                    Capability.USAGE_STATS,
                                    "Search also counts apps you open from notifications or recent apps, so they rank by how much you use them.",
                                )
                            }
                        }
                    }
                }
                ActionRow("Forget what search learned", "Forget") { confirmForget = true }
            }
        }
        if (BuildConfig.DEBUG) {
            item(key = "hits") { SearchHitsCard(forgets) }
        }
        item(key = "when_you_search") {
            SettingsCard(label = "When you search") {
                SearchType.entries.filterNot { it.inResults }.forEach { type ->
                    SwitchRow(type.label, type !in off) { setOn(type, it) }
                }
            }
        }
        item(key = "shortcuts") {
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
        }
        if (enabled && apps.isNotEmpty()) {
            settingsCardItems(ordered, key = { it.appPackage }, label = "Show shortcuts from", animate = true) { app ->
                // Keyed on scope: the same switch means "hidden" under all
                // apps and "picked" under apps I pick.
                var allowed by remember(scope) { mutableStateOf(prefs.isDrawerShortcutAllowed(app.appPackage)) }
                SwitchRow(app.appLabel, allowed) {
                    prefs.setDrawerShortcutAllowed(app.appPackage, it)
                    allowed = it
                    viewModel.getAppList()
                }
            }
        }
    }

    if (confirmForget) {
        FtwSheet(onDismiss = { confirmForget = false }, title = "Forget what search learned?") {
            SheetText("Results go back to name order until search learns again. Pins stay.")
            PopupButtons(ghost = "Cancel", solid = "Forget", danger = true, onGhost = { confirmForget = false }) {
                confirmForget = false
                coroutines.launch {
                    UsageStore.reset(context)
                    forgets++
                    context.showToast("Search forgot what it learned")
                }
            }
        }
    }
}

/** Debug builds: how often the open was the first row, by letters typed. */
@Composable
private fun SearchHitsCard(forgets: Int) {
    val context = LocalContext.current
    val hits by produceState(emptyList<SearchHits>(), forgets) { value = UsageStore.hits(context) }
    SettingsCard(label = "First row hits") {
        if (hits.isEmpty()) ValueRow("Opens from search", "None yet")
        hits.forEach { row ->
            val letters = when {
                row.letters >= UsageSnapshot.MAX_PREFIX -> "${row.letters}+ letters"
                row.letters == 1 -> "1 letter"
                else -> "${row.letters} letters"
            }
            ValueRow(letters, "${row.firstRow * 100 / row.picks.coerceAtLeast(1)}% of ${row.picks}")
        }
    }
}
