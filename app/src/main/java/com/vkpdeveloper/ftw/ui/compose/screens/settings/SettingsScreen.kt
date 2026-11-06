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
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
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
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.onboarding.AccessibilityOffSheet
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController

/** Every page inside Settings, with the page back goes to. */
enum class SettingsPane(val parent: SettingsPane?) {
    MAIN(null),
    APPEARANCE(MAIN),
    HABITS(MAIN),
    NEW_HABIT(HABITS),
    HABIT(HABITS),
    HABIT_HISTORY(HABIT),
    SEARCH(MAIN),
    FINANCE(MAIN),
    SPENDING(FINANCE),
    BUDGET(FINANCE),
    SUBSCRIPTIONS(FINANCE),
    CURRENCY(FINANCE),
    AI(MAIN),
    ASSISTANT(MAIN),
    AI_USAGE(AI),
    AI_MODEL(AI),
    AI_SETUP(AI),
    AI_SCOPES(AI),
    AI_ACTIVITY(AI),
    AI_MEMORY(AI),
    AI_SCHEDULED(AI),
    AI_ERRANDS(AI),
    AI_WRITING(AI),
    AI_LANGUAGES(AI),
    NOTIFICATION_HISTORY(AI_SCOPES),
    SETUP(MAIN),
    // Opened from Setup and from Finance; back returns to Setup.
    SPEND_WIZARD(SETUP),
    BACKUP(MAIN),
    SYSTEM(MAIN),
    PAUSED_APPS(SYSTEM),
    APP_LOCK(SYSTEM),
    LET_THROUGH(SYSTEM),
    BATCHES(SYSTEM),
    OFFERS(MAIN),
    PROFILES(MAIN),
    PROFILE(PROFILES),
    WELLBEING(MAIN),
    WHAT_FOR(WELLBEING),
    PURPOSE(WELLBEING),
    HOME_LINE(AI),
    BRIEFS(AI),
}

/**
 * App lock's page shows only right after a successful prompt, so a Settings
 * restored after a recreate or process death opens one level up instead.
 */
private val PaneSaver = Saver<SettingsPane, SettingsPane>(
    save = { if (it == SettingsPane.APP_LOCK) SettingsPane.SYSTEM else it },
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
    val chatGptState by chatGptViewModel.uiState.collectAsStateWithLifecycle()
    // Opening App lock and every change to it asks for the fingerprint or
    // screen lock, every time. Its page closes whenever FTW goes to the
    // background or the screen turns off, so coming back asks again.
    val appLock = remember(context) { AppLock.changes(context) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (pane == SettingsPane.APP_LOCK) pane = SettingsPane.SYSTEM
    }
    fun openAppLock() {
        viewModel.getAppList()
        appLock.ask("Open App lock") { pane = SettingsPane.APP_LOCK }
    }
    // From drawer search. Lands on System first, so a cancelled prompt still
    // leaves the App lock row in view.
    val appLockRequested by viewModel.openAppLock.collectAsStateWithLifecycle()
    LaunchedEffect(appLockRequested) {
        if (!appLockRequested) return@LaunchedEffect
        viewModel.openAppLock.value = false
        pane = SettingsPane.SYSTEM
        openAppLock()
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
        if (prefs.firstSettingsOpen) {
            viewModel.showDialog.postValue(Constants.Dialog.ABOUT)
            prefs.firstSettingsOpen = false
        }
        if (!prefs.proMessageShown && prefs.userState == Constants.UserState.SHARE) {
            prefs.proMessageShown = true
            viewModel.showDialog.postValue(Constants.Dialog.PRO_MESSAGE)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = androidx.lifecycle.Observer<Boolean> { isDefault ->
            if (isDefault) prefs.toShowHintCounter += 1
        }
        viewModel.isFtwDefault.observe(lifecycleOwner, observer)
        onDispose { viewModel.isFtwDefault.removeObserver(observer) }
    }

    val requestedPane by com.vkpdeveloper.ftw.ui.compose.screens.home.HomeRequests.settingsPane.collectAsStateWithLifecycle()
    LaunchedEffect(requestedPane) {
        val target = requestedPane ?: return@LaunchedEffect
        com.vkpdeveloper.ftw.ui.compose.screens.home.HomeRequests.settingsPane.value = null
        viewModel.getAppList()
        pane = target
    }

    val assistantHandoff by com.vkpdeveloper.ftw.assistant.AssistantHandoff.pending.collectAsStateWithLifecycle()
    LaunchedEffect(assistantHandoff) {
        if (assistantHandoff != com.vkpdeveloper.ftw.assistant.AssistantHandoff.AI_SETTINGS) return@LaunchedEffect
        com.vkpdeveloper.ftw.assistant.AssistantHandoff.consume(com.vkpdeveloper.ftw.assistant.AssistantHandoff.AI_SETTINGS)
        pane = SettingsPane.AI
    }
    val parent = pane.parent
    BackHandler(enabled = parent != null) { if (parent != null) pane = parent }
    val up: () -> Unit = { parent?.let { pane = it } }

    CompositionLocalProvider(LocalPrivacyMode provides privacyMode, LocalSettingsInsets provides insets) {
        CapabilityEnabler(prefs) { enable ->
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
                when (current) {
                    SettingsPane.MAIN -> SettingsRoot(
                        prefs = prefs,
                        enable = enable,
                        aiName = AiGate.mode(context).let { if (it == AiMode.ON) chatGptState.persona.botName else it.label },
                        onOpen = { pane = it },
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
                    SettingsPane.SEARCH -> SearchPage(prefs, viewModel, onEnable = enable, onBack = up)
                    SettingsPane.FINANCE -> FinancePage(prefs, onBack = up, onOpen = { pane = it })
                    SettingsPane.SPENDING -> SpendingPage(viewModel, onBack = up)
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
                        onRefreshUsage = chatGptViewModel::refreshUsage,
                        onSelectDefaultModel = chatGptViewModel::selectDefaultModel,
                        onSelectDefaultReasoning = chatGptViewModel::selectDefaultReasoning,
                        onSignOut = chatGptViewModel::disconnect,
                        onOpen = { pane = it },
                        savedChatCount = chatGptViewModel::savedChatCount,
                        onDeleteAllChats = chatGptViewModel::deleteAllChats,
                    )
                    SettingsPane.ASSISTANT -> AssistantPage(prefs, onBack = up)
                    SettingsPane.AI_USAGE -> AiUsagePage(state = chatGptState, onBack = up)
                    SettingsPane.AI_MODEL -> AiModelPage(
                        local = com.vkpdeveloper.ftw.ai.AiGate.mode(context) == com.vkpdeveloper.ftw.ai.AiMode.LOCAL,
                        chatConnected = chatGptState.accountState == com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState.READY,
                        onOpenChat = onOpenChat,
                        onBack = up,
                    )
                    SettingsPane.AI_SETUP -> AiSetupPage(viewModel, onBack = up)
                    SettingsPane.AI_SCOPES -> AiScopesPage(onEnable = enable, onBack = up, onOpen = { pane = it })
                    SettingsPane.AI_ACTIVITY -> AiActivityPage(onBack = up)
                    SettingsPane.AI_MEMORY -> MemoryPage(onBack = up)
                    SettingsPane.AI_SCHEDULED -> ScheduledPage(prefs, onEnable = enable, onBack = up)
                    SettingsPane.AI_ERRANDS -> ErrandsPage(onBack = up)
                    SettingsPane.AI_WRITING -> WritingPage(onBack = up)
                    SettingsPane.AI_LANGUAGES -> AiLanguagesPage(onBack = up)
                    SettingsPane.NOTIFICATION_HISTORY -> NotificationHistoryPage(viewModel, prefs, onEnable = enable, onBack = up)
                    SettingsPane.SETUP -> SetupPage(
                        prefs = prefs,
                        onEnable = enable,
                        onBack = up,
                        onShowTour = {
                            pane = SettingsPane.MAIN
                            onShowTour()
                        },
                    )
                    SettingsPane.SPEND_WIZARD -> SpendTrackerSetupPage(prefs, onEnable = enable, onDone = up)
                    SettingsPane.BACKUP -> BackupPage(
                        prefs = prefs,
                        applyLoadedLock = ::applyLoadedLock,
                        onBack = up,
                        // Recreate so the restored Prefs (text size, font, ink,
                        // currency, aliases) are read again from the start.
                        onRestoreFinished = { (context as? android.app.Activity)?.recreate() },
                    )
                    SettingsPane.SYSTEM -> SystemPage(
                        prefs = prefs,
                        applyLoadedLock = ::applyLoadedLock,
                        onEnable = enable,
                        onBack = up,
                        onOpenPausedApps = {
                            viewModel.getAppList()
                            pane = SettingsPane.PAUSED_APPS
                        },
                        onOpenAppLock = ::openAppLock,
                        onOpenLetThrough = { pane = SettingsPane.LET_THROUGH },
                        onOpenBatches = { pane = SettingsPane.BATCHES },
                    )
                    SettingsPane.LET_THROUGH -> LetThroughPage(prefs, onEnable = enable, onBack = up)
                    SettingsPane.BATCHES -> BatchesPage(prefs, onEnable = enable, onBack = up)
                    SettingsPane.PAUSED_APPS -> PausedAppsPage(viewModel, onEnable = enable, onBack = up)
                    SettingsPane.APP_LOCK -> AppLockPage(
                        viewModel = viewModel,
                        prefs = prefs,
                        changes = appLock,
                        onEnable = enable,
                        onBack = up,
                    )
                    SettingsPane.OFFERS -> OffersPage(prefs, onEnable = enable, onBack = up)
                    SettingsPane.PROFILES -> ProfilesPage(onBack = up, onOpen = {
                        profileId = it
                        pane = SettingsPane.PROFILE
                    })
                    SettingsPane.PROFILE -> ProfilePage(profileId, viewModel, onEnable = enable, onBack = up)
                    SettingsPane.WELLBEING -> WellbeingPage(prefs, onBack = up, onOpen = {
                        viewModel.getAppList()
                        pane = it
                    })
                    SettingsPane.WHAT_FOR -> WhatForPage(viewModel, onBack = up)
                    SettingsPane.PURPOSE -> PurposePage(viewModel, prefs, onEnable = enable, onBack = up)
                    SettingsPane.HOME_LINE -> HomeLinePage(prefs, onEnable = enable, onBack = up)
                    SettingsPane.BRIEFS -> BriefsPage(prefs, onEnable = enable, onBack = up)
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
    val setupOn = remember {
        SETUP_CAPABILITIES.count { PermissionStatus.isGranted(context, prefs, it) }
    }
    // Android P+ locks through the accessibility service; older versions use
    // device admin, which HomeFragment checks through lockModeOn.
    val usesService = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    var lockOn by remember { mutableStateOf(if (usesService) isAccessServiceEnabled(context) else prefs.lockModeOn) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (usesService) lockOn = isAccessServiceEnabled(context)
    }
    var turnOffLock by remember { mutableStateOf(false) }
    if (turnOffLock) AccessibilityOffSheet(onDismiss = { turnOffLock = false })
    val offersOn = remember {
        prefs.offersFilterEnabled && PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.NOTIFICATION_LISTENER)
    }
    SettingsPage(title = "Settings", onBack = null) {
        SettingsCard(label = "Launcher") {
            NavRow("Profiles", value = com.vkpdeveloper.ftw.profiles.ProfileStore.active(context).name) { onOpen(SettingsPane.PROFILES) }
            NavRow("Appearance", value = FtwFontController.selected.displayName) { onOpen(SettingsPane.APPEARANCE) }
            NavRow("Search") { onOpen(SettingsPane.SEARCH) }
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
        }
        SettingsCard(label = "Life") {
            NavRow("Habits") { onOpen(SettingsPane.HABITS) }
            NavRow("Finance") { onOpen(SettingsPane.FINANCE) }
            NavRow("Wellbeing") { onOpen(SettingsPane.WELLBEING) }
            NavRow("AI", value = aiName) { onOpen(SettingsPane.AI) }
            // Over apps the assistant needs cloud AI; with AI off it stays out of sight.
            if (com.vkpdeveloper.ftw.ai.AiGate.cloudAllowed(LocalContext.current))
                NavRow("Assistant", value = if (prefs.assistantEnabled) "On" else "Off") { onOpen(SettingsPane.ASSISTANT) }
        }
        SettingsCard(label = "Device") {
            NavRow("Setup", value = "$setupOn of ${SETUP_CAPABILITIES.size}") { onOpen(SettingsPane.SETUP) }
            // Read from the controller: a just-finished backup isn't in Prefs yet.
            NavRow("Backup", value = BackupController.menuSubtitle(context)) { onOpen(SettingsPane.BACKUP) }
            NavRow("Offers", value = if (offersOn) "On" else "Off") { onOpen(SettingsPane.OFFERS) }
            NavRow("System") { onOpen(SettingsPane.SYSTEM) }
        }
        SettingsNote("ftw ${BuildConfig.VERSION_NAME}")
    }
}
