package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.backup.BackupController
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.BudgetReminderScheduler
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.AccessibilityOffSheet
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
    SETUP(MAIN),
    // Opened from Setup and from Finance; back returns to Setup.
    SPEND_WIZARD(SETUP),
    BACKUP(MAIN),
    SYSTEM(MAIN),
    PAUSED_APPS(SYSTEM),
    APP_LOCK(SYSTEM),
    OFFERS(MAIN),
    PROFILES(MAIN),
    PROFILE(PROFILES),
}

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
    // lands back on the same page.
    var pane by rememberSaveable { mutableStateOf(SettingsPane.MAIN) }
    // The habit HABIT and HABIT_HISTORY show.
    var habitId by rememberSaveable { mutableStateOf("") }
    var profileId by rememberSaveable { mutableStateOf("") }
    val chatGptState by chatGptViewModel.uiState.collectAsStateWithLifecycle()
    // Changes that could unlock apps ask for the fingerprint or screen lock
    // first. One success covers the rest of this Settings visit; leaving FTW
    // or turning the screen off ends the visit. With no screen lock nothing is
    // locked, so there is nothing to protect and nothing to ask with.
    var appLockConfirmed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { appLockConfirmed = false }
    fun askToUnlock(decide: (allowed: Boolean) -> Unit) {
        if (appLockConfirmed || !AppLock.canAuthenticate(context)) return decide(true)
        val activity = context as? FragmentActivity ?: return decide(false)
        AppLock.confirm(activity, "Confirm it's you", onCancel = { decide(false) }) {
            appLockConfirmed = true
            decide(true)
        }
    }
    fun confirmFirst(change: () -> Unit) = askToUnlock { allowed -> if (allowed) change() }
    // A restore writes App lock settings straight from the backup.
    fun confirmWhileLocked(change: () -> Unit) {
        if (prefs.appLockEnabled) confirmFirst(change) else change()
    }
    // A config.json load that would unlock apps holds the App lock part back
    // and applies the rest. Confirming applies it too; then [then] runs either way.
    fun confirmHeldBackLock(loaded: AppConfig?, then: () -> Unit) {
        val held = loaded?.let { AppConfigStore.heldBackLock(prefs, it) } ?: return then()
        askToUnlock { allowed ->
            if (allowed) AppLock.apply(context, held)
            then()
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            prefs.budgetReminderEnabled = true
            BudgetReminderScheduler.schedule(context)
            context.showToast(context.getString(R.string.budget_reminder_enabled))
        } else {
            context.showToast(context.getString(R.string.budget_reminder_disabled))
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
                        aiName = if (prefs.chatGptEnabled) chatGptState.persona.botName else null,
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
                    SettingsPane.SEARCH -> SearchPage(prefs, viewModel, onBack = up)
                    SettingsPane.FINANCE -> FinancePage(prefs, onBack = up, onOpen = { pane = it })
                    SettingsPane.SPENDING -> SpendingPage(viewModel, onBack = up)
                    SettingsPane.BUDGET -> BudgetPage(
                        prefs = prefs,
                        notificationPermission = notificationPermission,
                        onBack = up,
                        onOpenSubscriptions = { pane = SettingsPane.SUBSCRIPTIONS },
                    )
                    SettingsPane.SUBSCRIPTIONS -> SubscriptionsPage(onBack = up)
                    SettingsPane.CURRENCY -> CurrencyPage(prefs, onBack = up)
                    SettingsPane.AI -> AiPage(
                        prefs = prefs,
                        state = chatGptState,
                        onBack = up,
                        onOpenChat = onOpenChat,
                        onMeetYourBot = onMeetYourBot,
                        onRefresh = chatGptViewModel::refreshLocalSettings,
                        onSelectModel = chatGptViewModel::selectModel,
                        onSelectReasoning = chatGptViewModel::selectReasoning,
                        onSignOut = chatGptViewModel::disconnect,
                    )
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
                        confirmRestore = ::confirmWhileLocked,
                        onBack = up,
                        // Recreate so the restored Prefs (text size, font, ink,
                        // currency, aliases) are read again from the start.
                        onRestoreFinished = { (context as? android.app.Activity)?.recreate() },
                    )
                    SettingsPane.SYSTEM -> SystemPage(
                        prefs = prefs,
                        confirmLoadedLock = ::confirmHeldBackLock,
                        onEnable = enable,
                        onBack = up,
                        onOpenPausedApps = {
                            viewModel.getAppList()
                            pane = SettingsPane.PAUSED_APPS
                        },
                        onOpenAppLock = {
                            viewModel.getAppList()
                            pane = SettingsPane.APP_LOCK
                        },
                    )
                    SettingsPane.PAUSED_APPS -> PausedAppsPage(viewModel, onEnable = enable, onBack = up)
                    SettingsPane.APP_LOCK -> AppLockPage(
                        viewModel = viewModel,
                        prefs = prefs,
                        confirmFirst = ::confirmFirst,
                        onEnable = enable,
                        onBack = up,
                    )
                    SettingsPane.OFFERS -> OffersPage(prefs, onEnable = enable, onBack = up)
                    SettingsPane.PROFILES -> ProfilesPage(onBack = up, onOpen = {
                        profileId = it
                        pane = SettingsPane.PROFILE
                    })
                    SettingsPane.PROFILE -> ProfilePage(profileId, viewModel, onEnable = enable, onBack = up)
                }
            }
        }
    }
}

@Composable
private fun SettingsRoot(
    prefs: Prefs,
    enable: EnableCapability,
    aiName: String?,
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
            NavRow("AI", value = aiName ?: "Off") { onOpen(SettingsPane.AI) }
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
