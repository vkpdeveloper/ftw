package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.backup.BackupController
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.onboarding.AccessibilityOffSheet
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.ScreenLockNeededSheet
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.screens.home.DockSearch
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.widgets.WidgetsLab

/** Every page inside Settings, with the page back goes to. */
enum class SettingsPane(val parent: SettingsPane?) {
    MAIN(null),
    APPEARANCE(MAIN),
    HABITS(MAIN),
    NEW_HABIT(HABITS),
    HABIT(HABITS),
    HABIT_HISTORY(HABIT),
    SEARCH(MAIN),
    SEARCH_TYPES(SEARCH),
    SEARCH_SHORTCUTS(SEARCH),
    FINANCE(MAIN),
    SPENDING(FINANCE),
    BUDGET(FINANCE),
    SUBSCRIPTIONS(FINANCE),
    CURRENCY(FINANCE),
    AI(MAIN),
    AI_SCOPES(AI),
    FOCUS(MAIN),
    FOCUS_APPS(FOCUS),
    AI_ADVANCED(AI),
    SETUP(MAIN),
    // Opened from Finance; back returns there.
    SPEND_WIZARD(FINANCE),
    BACKUP(MAIN),
    // Shown as Advanced: the storage folder and the repair tools.
    SYSTEM(MAIN),
    PAUSED_APPS(MAIN),
    APP_LOCK(MAIN),
    NOTIFICATIONS(MAIN),
    // Shown as Quiet promotions.
    OFFERS(NOTIFICATIONS),
    PROFILES(MAIN),
    PROFILE(PROFILES),
    COMPUTERS(MAIN),
    PAIR_COMPUTER(COMPUTERS),
    COMPUTER_NOTIFICATIONS(COMPUTERS),
    PHONE_CONTROL(COMPUTERS),
    // One paired computer, by its fingerprint.
    COMPUTER(COMPUTERS),
    // Full build only; the Play build has no row for it.
    UPDATES(MAIN),
    ABOUT(MAIN),
    PRIVACY(ABOUT),
}

/**
 * App lock's page shows only right after a successful prompt, and Pair a
 * computer opens a pairing window only while it shows, so a Settings
 * restored after a recreate or process death opens one level up instead.
 */
private val PaneSaver = Saver<SettingsPane, SettingsPane>(
    save = {
        when (it) {
            SettingsPane.APP_LOCK -> SettingsPane.MAIN
            SettingsPane.PAIR_COMPUTER -> SettingsPane.COMPUTERS
            else -> it
        }
    },
    restore = { it },
)

/**
 * Settings as a view inside home. [insets] keeps every page clear of the
 * status bar and the dock. Back walks up one page at a time; from the top
 * page it is home's back that returns to Essentials.
 */
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    chatGptViewModel: ChatGptViewModel,
    insets: PaddingValues,
    onOpenChat: () -> Unit,
    onMeetYourBot: () -> Unit,
    onShowTour: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val privacyMode = remember { mutableStateOf(prefs.privacyMode) }
    // Saveable so a theme or text size change (which recreates the activity)
    // lands back on the same page. Never back inside App lock, though: see PaneSaver.
    var pane by rememberSaveable(stateSaver = PaneSaver) { mutableStateOf(SettingsPane.MAIN) }
    // The habit HABIT and HABIT_HISTORY show.
    var habitId by rememberSaveable { mutableStateOf("") }
    var profileId by rememberSaveable { mutableStateOf("") }
    // The computer COMPUTER shows, by fingerprint.
    var computerId by rememberSaveable { mutableStateOf("") }
    // Set by a tap on the "ready to install" notification; Updates starts the install and clears it.
    var installUpdate by remember { mutableStateOf(false) }
    val chatGptState by chatGptViewModel.uiState.collectAsStateWithLifecycle()
    // Opening App lock and every change to it asks for the fingerprint or
    // screen lock, every time. Its page closes whenever FTW goes to the
    // background or the screen turns off, so coming back asks again.
    var needsScreenLock by remember { mutableStateOf(false) }
    if (needsScreenLock) ScreenLockNeededSheet(onDismiss = { needsScreenLock = false })
    val appLock = remember(context) { AppLock.changes(context, onNoScreenLock = { needsScreenLock = true }) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (pane == SettingsPane.APP_LOCK) pane = SettingsPane.MAIN
    }
    fun openAppLock() {
        viewModel.getAppList()
        appLock.ask("Open App lock") { pane = SettingsPane.APP_LOCK }
    }
    // From drawer search. Lands on Settings first, so a cancelled prompt still
    // leaves the App lock row in view.
    val appLockRequested by viewModel.openAppLock.collectAsStateWithLifecycle()
    LaunchedEffect(appLockRequested) {
        if (!appLockRequested) return@LaunchedEffect
        viewModel.openAppLock.value = false
        pane = SettingsPane.MAIN
        openAppLock()
    }
    val paneRequested by viewModel.openSettingsPane.collectAsStateWithLifecycle()
    LaunchedEffect(paneRequested) {
        val requested = paneRequested ?: return@LaunchedEffect
        viewModel.openSettingsPane.value = null
        // These pages list installed apps, as when opened from their rows.
        if (requested == SettingsPane.PAUSED_APPS || requested == SettingsPane.COMPUTER_NOTIFICATIONS) viewModel.getAppList()
        pane = requested
    }
    // A config.json load or a restore applies everything except App lock.
    // If it changes App lock, a successful prompt applies that part too;
    // [then] runs either way.
    fun applyLoadedLock(loaded: AppConfig?, then: () -> Unit) {
        val held = loaded?.let { AppConfigStore.heldBackLock(prefs, it) } ?: return then()
        appLock.ask(AppLock.APPLY_LOADED, onDenied = then) {
            AppLock.apply(context, held)
            then()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.isFtwDefault()
        chatGptViewModel.refreshLocalSettings()
        prefs.firstSettingsOpen = false
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = androidx.lifecycle.Observer<Boolean> { isDefault ->
            if (isDefault) prefs.toShowHintCounter += 1
        }
        viewModel.isFtwDefault.observe(lifecycleOwner, observer)
        onDispose { viewModel.isFtwDefault.removeObserver(observer) }
    }

    val assistantHandoff by com.vkpdeveloper.ftw.assistant.AssistantHandoff.pending.collectAsStateWithLifecycle()
    LaunchedEffect(assistantHandoff) {
        val handoff = assistantHandoff ?: return@LaunchedEffect
        pane = when (handoff) {
            com.vkpdeveloper.ftw.assistant.AssistantHandoff.AI_SETTINGS -> SettingsPane.AI
            com.vkpdeveloper.ftw.assistant.AssistantHandoff.AI_SCOPES -> SettingsPane.AI_SCOPES
            com.vkpdeveloper.ftw.assistant.AssistantHandoff.COMPUTERS_SETTINGS -> SettingsPane.COMPUTERS
            com.vkpdeveloper.ftw.assistant.AssistantHandoff.PAIR_COMPUTER -> SettingsPane.PAIR_COMPUTER
            com.vkpdeveloper.ftw.assistant.AssistantHandoff.UPDATE_INSTALL -> SettingsPane.UPDATES.also { installUpdate = true }
            else -> return@LaunchedEffect
        }
        com.vkpdeveloper.ftw.assistant.AssistantHandoff.consume(handoff)
    }
    LaunchedEffect(pane) { com.vkpdeveloper.ftw.analytics.Analytics.settingsOpened(pane.name) }
    val parent = pane.parent
    BackHandler(enabled = parent != null) { if (parent != null) pane = parent }
    val up: () -> Unit = { parent?.let { pane = it } }
    // Pages on the way back (Settings under Setup, say) keep their scroll, so
    // back lands where you left. Any other page opens fresh from the top.
    val pageStates = rememberSaveableStateHolder()
    LaunchedEffect(pane) {
        val path = generateSequence(pane) { it.parent }.toSet()
        SettingsPane.entries.filterNot { it in path }.forEach { pageStates.removeState(it.name) }
    }

    CompositionLocalProvider(LocalPrivacyMode provides privacyMode, LocalSettingsInsets provides insets) {
        CapabilityEnabler(prefs) { enable ->
            // Glass: one scrim behind every page, so it stays put while pages slide.
            SettingsBackdrop {
            AnimatedContent(
                targetState = pane,
                label = "settingsPane",
                transitionSpec = {
                    // Going up slides back; anything else (deeper, or across
                    // to a sibling like a new habit's page) comes in from the right.
                    val goingUp = generateSequence(initialState.parent) { it.parent }.contains(targetState)
                    val dir = if (goingUp) -1 else 1
                    val slide = tween<IntOffset>(220)
                    val fade = tween<Float>(220)
                    (slideInHorizontally(slide) { dir * it / 6 } + fadeIn(fade)) togetherWith
                        (slideOutHorizontally(slide) { -dir * it / 6 } + fadeOut(fade))
                },
            ) { current ->
                pageStates.SaveableStateProvider(current.name) {
                    when (current) {
                        SettingsPane.MAIN -> SettingsRoot(
                            prefs = prefs,
                            enable = enable,
                            aiName = chatGptState.persona.botName,
                            onOpen = { target ->
                                when (target) {
                                    SettingsPane.APP_LOCK -> openAppLock()
                                    // Rows here and the search results: these pages list installed apps.
                                    SettingsPane.PAUSED_APPS, SettingsPane.COMPUTER_NOTIFICATIONS -> {
                                        viewModel.getAppList()
                                        pane = target
                                    }
                                    else -> pane = target
                                }
                            },
                        )
                        SettingsPane.HABITS -> HabitsPage(
                            onBack = up,
                            onNew = { pane = SettingsPane.NEW_HABIT },
                            onOpen = {
                                habitId = it
                                pane = SettingsPane.HABIT
                            },
                        )
                        SettingsPane.NEW_HABIT -> NewHabitPage(onEnable = enable, onBack = up, onAdded = up)
                        SettingsPane.HABIT -> HabitPage(
                            habitId = habitId,
                            onEnable = enable,
                            onBack = up,
                            onOpenHistory = { pane = SettingsPane.HABIT_HISTORY },
                        )
                        SettingsPane.HABIT_HISTORY -> HabitHistoryPage(habitId = habitId, onBack = up)
                        SettingsPane.APPEARANCE -> AppearancePage(prefs, viewModel, onBack = up, onEnable = enable)
                        SettingsPane.SEARCH -> SearchPage(prefs, viewModel, onEnable = enable, onBack = up, onOpen = { pane = it })
                        SettingsPane.SEARCH_TYPES -> SearchTypesPage(prefs, onBack = up)
                        SettingsPane.SEARCH_SHORTCUTS -> SearchShortcutsPage(prefs, viewModel, onBack = up)
                        SettingsPane.FINANCE -> FinancePage(prefs, onBack = up, onOpen = { pane = it })
                        SettingsPane.SPENDING -> SpendingPage(onBack = up)
                        SettingsPane.BUDGET -> BudgetPage(
                            prefs = prefs,
                            onEnable = enable,
                            onBack = up,
                            onOpenSubscriptions = { pane = SettingsPane.SUBSCRIPTIONS },
                        )
                        SettingsPane.SUBSCRIPTIONS -> SubscriptionsPage(onEnable = enable, onBack = up)
                        SettingsPane.CURRENCY -> CurrencyPage(prefs, onBack = up)
                        SettingsPane.AI -> AiPage(
                            prefs = prefs,
                            state = chatGptState,
                            onBack = up,
                            onOpenChat = onOpenChat,
                            onMeetYourBot = onMeetYourBot,
                            onRefresh = chatGptViewModel::refreshLocalSettings,
                            onSelectDefaultReasoning = chatGptViewModel::selectDefaultReasoning,
                            onSignOut = chatGptViewModel::disconnect,
                            onOpenScopes = { pane = SettingsPane.AI_SCOPES },
                            onOpenAdvanced = { pane = SettingsPane.AI_ADVANCED },
                        )
                        SettingsPane.AI_SCOPES -> AiScopesPage(prefs, onBack = up)
                        SettingsPane.AI_ADVANCED -> AiAdvancedPage(
                            prefs = prefs,
                            state = chatGptState,
                            onBack = up,
                            onSelectDefaultModel = chatGptViewModel::selectDefaultModel,
                            onSelectDefaultReasoning = chatGptViewModel::selectDefaultReasoning,
                        )
                        SettingsPane.FOCUS -> FocusPage(
                            prefs = prefs,
                            onEnable = enable,
                            onBack = up,
                            onStart = { viewModel.showDeepModeStartSheet.call() },
                            onOpenApps = { pane = SettingsPane.FOCUS_APPS },
                        )
                        SettingsPane.FOCUS_APPS -> FocusAppsPage(viewModel, onBack = up)
                        SettingsPane.SETUP -> SetupPage(prefs = prefs, onEnable = enable, onBack = up)
                        SettingsPane.SPEND_WIZARD -> SpendTrackerSetupPage(prefs, onEnable = enable, onDone = up)
                        SettingsPane.BACKUP -> BackupPage(
                            prefs = prefs,
                            applyLoadedLock = ::applyLoadedLock,
                            onBack = up,
                            // Recreate so the restored Prefs (text size, font, ink,
                            // currency, aliases) are read again from the start.
                            onRestoreFinished = { (context as? android.app.Activity)?.recreate() },
                        )
                        SettingsPane.SYSTEM -> AdvancedPage(
                            applyLoadedLock = ::applyLoadedLock,
                            onBack = up,
                            onRebuildMoney = viewModel::rebuildSpentsDatabase,
                        )
                        SettingsPane.PAUSED_APPS -> PausedAppsPage(viewModel, onEnable = enable, onBack = up)
                        SettingsPane.APP_LOCK -> AppLockPage(
                            viewModel = viewModel,
                            prefs = prefs,
                            changes = appLock,
                            onEnable = enable,
                            onBack = up,
                        )
                        SettingsPane.NOTIFICATIONS -> NotificationsPage(prefs, onEnable = enable, onBack = up, onOpen = { pane = it })
                        SettingsPane.OFFERS -> OffersPage(prefs, onEnable = enable, onBack = up)
                        SettingsPane.PROFILES -> ProfilesPage(onBack = up, onOpen = {
                            profileId = it
                            pane = SettingsPane.PROFILE
                        })
                        SettingsPane.PROFILE -> ProfilePage(profileId, viewModel, onEnable = enable, onBack = up)
                        SettingsPane.COMPUTERS -> ComputersPage(
                            prefs = prefs,
                            onEnable = enable,
                            onBack = up,
                            onPair = { pane = SettingsPane.PAIR_COMPUTER },
                            onOpenNotificationApps = {
                                viewModel.getAppList()
                                pane = SettingsPane.COMPUTER_NOTIFICATIONS
                            },
                            onOpenControl = { pane = SettingsPane.PHONE_CONTROL },
                            onOpenComputer = {
                                computerId = it
                                pane = SettingsPane.COMPUTER
                            },
                        )
                        SettingsPane.PAIR_COMPUTER -> PairComputerPage(onEnable = enable, onBack = up)
                        SettingsPane.COMPUTER_NOTIFICATIONS -> NotificationAppsPage(viewModel, prefs, onBack = up)
                        SettingsPane.PHONE_CONTROL -> PhoneControlPage(prefs, onBack = up)
                        // Not [up]: this page also leaves by itself once the computer is unpaired.
                        SettingsPane.COMPUTER -> ComputerPage(computerId, onBack = { pane = SettingsPane.COMPUTERS })
                        SettingsPane.UPDATES -> UpdatesPage(
                            prefs = prefs,
                            onBack = up,
                            installNow = installUpdate,
                            onInstallStarted = { installUpdate = false },
                        )
                        SettingsPane.ABOUT -> AboutPage(
                            prefs = prefs,
                            onBack = up,
                            onOpen = { pane = it },
                            onShowTour = {
                                pane = SettingsPane.MAIN
                                onShowTour()
                            },
                        )
                        SettingsPane.PRIVACY -> PrivacyPage(prefs, onBack = up)
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SettingsRoot(
    prefs: Prefs,
    enable: EnableCapability,
    aiName: String,
    onOpen: (SettingsPane) -> Unit,
) {
    val context = LocalContext.current
    // Android P+ locks through the accessibility service; older versions use
    // device admin, which HomeFragment checks through lockModeOn.
    val usesService = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    var lockOn by remember { mutableStateOf(if (usesService) isAccessServiceEnabled(context) else prefs.lockModeOn) }
    fun isHomeApp() = PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.DEFAULT_LAUNCHER)
    var homeApp by remember { mutableStateOf(isHomeApp()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (usesService) lockOn = isAccessServiceEnabled(context)
        homeApp = isHomeApp()
    }
    var turnOffLock by remember { mutableStateOf(false) }
    if (turnOffLock) AccessibilityOffSheet(onDismiss = { turnOffLock = false })
    val pausedCount = remember { PausedAppsStore(context).packages.size }
    val appLockOn = remember { prefs.appLockEnabled && AppLock.hasScreenLock(context) }
    WidgetsLab.ensureLoaded(context)
    val widgetsOn by WidgetsLab.enabled.collectAsStateWithLifecycle()
    val placedWidgets by WidgetsLab.placements.collectAsStateWithLifecycle()
    var confirmWidgetsOff by remember { mutableStateOf(false) }
    if (confirmWidgetsOff) {
        val count = placedWidgets.size
        com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet(onDismiss = { confirmWidgetsOff = false }, title = "Turn off widgets?") {
            com.vkpdeveloper.ftw.ui.compose.widgets.SheetText(
                if (count == 1) "The widget you placed is removed." else "The $count widgets you placed are removed."
            )
            com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons(
                ghost = "Keep",
                solid = "Turn off",
                danger = true,
                onGhost = { confirmWidgetsOff = false },
            ) {
                confirmWidgetsOff = false
                WidgetsLab.setEnabled(context, false)
            }
        }
    }
    // The dock's pill searches Settings here; with text in it, the page lists what matches.
    val search = DockSearch.remember("Search settings")
    val focusManager = LocalFocusManager.current
    SettingsPage(title = "Settings", onBack = null) {
        if (search.value.isNotBlank()) {
            SettingsSearchResults(search.value) { entry ->
                focusManager.clearFocus()
                // A row on this page: clearing the search shows it.
                if (entry.pane == SettingsPane.MAIN) search.value = "" else onOpen(entry.pane)
            }
            return@SettingsPage
        }
        SettingsCard(label = "Home") {
            NavRow("Appearance", value = "${FtwStyleController.selected.displayName} · ${FtwInkController.selected.displayName}") { onOpen(SettingsPane.APPEARANCE) }
            NavRow("Profiles", value = com.vkpdeveloper.ftw.profiles.ProfileStore.active(context).name) { onOpen(SettingsPane.PROFILES) }
            SwitchRow("Double-tap to lock", lockOn) { on ->
                when {
                    !usesService -> {
                        prefs.lockModeOn = on
                        lockOn = on
                    }
                    on -> enable(PermissionStatus.Capability.ACCESSIBILITY, "Double-tap empty space on home to lock the phone.")
                    else -> turnOffLock = true
                }
            }
            // Off removes every placed widget at once, so it asks first when any are placed.
            SwitchRow("Widgets", widgetsOn, subtitle = "Labs") { on ->
                if (!on && placedWidgets.isNotEmpty()) confirmWidgetsOff = true
                else WidgetsLab.setEnabled(context, on)
            }
        }
        SettingsCard {
            NavRow("Search") { onOpen(SettingsPane.SEARCH) }
        }
        SettingsCard(label = "Focus") {
            NavRow("Focus", subtitle = "Deep mode") { onOpen(SettingsPane.FOCUS) }
            NavRow("Paused apps", value = if (pausedCount == 1) "1 app" else "$pausedCount apps") { onOpen(SettingsPane.PAUSED_APPS) }
            NavRow("App lock", value = if (appLockOn) "On" else "Off") { onOpen(SettingsPane.APP_LOCK) }
        }
        SettingsCard(label = "Life") {
            NavRow("Habits") { onOpen(SettingsPane.HABITS) }
            NavRow("Finance") { onOpen(SettingsPane.FINANCE) }
        }
        SettingsCard {
            NavRow(aiName, value = prefs.aiMode.label, subtitle = "AI assistant") { onOpen(SettingsPane.AI) }
            NavRow("Notifications") { onOpen(SettingsPane.NOTIFICATIONS) }
            NavRow("Computers", value = computersValue(prefs)) { onOpen(SettingsPane.COMPUTERS) }
        }
        SettingsCard(label = "Phone and data") {
            NavRow(
                "Permissions",
                value = if (homeApp) "Home app: on" else "Not your home app",
                valueColor = if (homeApp) null else attentionColor(),
            ) { onOpen(SettingsPane.SETUP) }
            // Read from the controller: a just-finished backup isn't in Prefs yet.
            NavRow("Backup", value = BackupController.menuSubtitle(context)) { onOpen(SettingsPane.BACKUP) }
            UpdatesRow { onOpen(SettingsPane.UPDATES) }
            NavRow("Advanced") { onOpen(SettingsPane.SYSTEM) }
        }
        SettingsCard {
            NavRow("About CalmOS", value = BuildConfig.VERSION_NAME) { onOpen(SettingsPane.ABOUT) }
        }
    }
}
