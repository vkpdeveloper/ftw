package com.vkpdeveloper.ftw.ui.compose.screens

import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.screens.home.homeSurface
import com.vkpdeveloper.ftw.ui.compose.screens.home.homePress
import com.vkpdeveloper.ftw.ui.compose.screens.home.homeIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupCard
import com.vkpdeveloper.ftw.ui.compose.dialogs.WaitingSpendsRow
import com.vkpdeveloper.ftw.ui.compose.dialogs.waitingSpendCount
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.WindowInsets as ComposeInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.util.Consumer
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.helper.openAppInfo
import com.vkpdeveloper.ftw.helper.uninstall
import com.vkpdeveloper.ftw.notifications.NotifiedApps
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.screens.home.AppNameList
import com.vkpdeveloper.ftw.ui.compose.screens.home.AppSheet
import com.vkpdeveloper.ftw.ui.compose.screens.home.AppSheetTarget
import com.vkpdeveloper.ftw.ui.compose.screens.home.LinkSheet
import com.vkpdeveloper.ftw.ui.compose.screens.home.ShortcutSheet
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcuts
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.LinkOpener
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.ui.compose.screens.home.TaskSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.DeepModeActive
import com.vkpdeveloper.ftw.ui.compose.screens.home.DeepModeEndSheet
import com.vkpdeveloper.ftw.ui.compose.screens.home.DeepModeStartSheet
import com.vkpdeveloper.ftw.helper.DeepModeTime
import com.vkpdeveloper.ftw.helper.FocusWeek
import com.vkpdeveloper.ftw.habits.HabitMilestones
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane
import com.vkpdeveloper.ftw.ui.compose.screens.home.EssentialApp
import com.vkpdeveloper.ftw.ui.compose.screens.home.Essentials
import com.vkpdeveloper.ftw.ui.compose.screens.home.EditHomeDone
import com.vkpdeveloper.ftw.ui.compose.screens.home.EditHomePrompt
import com.vkpdeveloper.ftw.ui.compose.screens.home.BedsideHideCapsule
import com.vkpdeveloper.ftw.ui.compose.screens.home.BedsideClockRules
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTimeLine
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTimeLineText
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTipLine
import com.vkpdeveloper.ftw.ui.compose.screens.home.MakeHomeCapsule
import com.vkpdeveloper.ftw.ui.compose.screens.home.NotificationDetail
import com.vkpdeveloper.ftw.ui.compose.screens.home.bedsideClockTouches
import com.vkpdeveloper.ftw.ui.compose.screens.home.onNextGesture
import com.vkpdeveloper.ftw.ui.compose.screens.home.rememberMinuteNow
import com.vkpdeveloper.ftw.ui.compose.screens.home.ProfileOverlays
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockViews
import com.vkpdeveloper.ftw.ui.compose.screens.home.neighbour
import com.vkpdeveloper.ftw.ui.compose.screens.home.otherProfileTasks
import com.vkpdeveloper.ftw.profiles.Profile
import com.vkpdeveloper.ftw.profiles.ProfileAuto
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.ui.compose.screens.home.ReorderableColumn
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeDock
import com.vkpdeveloper.ftw.ui.compose.screens.home.DockField
import com.vkpdeveloper.ftw.ui.compose.screens.home.DockSearch
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.rememberKeyboardMotion
import androidx.compose.ui.platform.LocalFocusManager
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeEmptyState
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView
import com.vkpdeveloper.ftw.ui.compose.screens.home.WidgetsPage
import com.vkpdeveloper.ftw.widgets.WidgetsLab
import androidx.lifecycle.compose.LifecycleStartEffect
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.ui.compose.screens.home.NotificationDot
import com.vkpdeveloper.ftw.ui.compose.screens.home.APP_ROW_PADDING
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import com.vkpdeveloper.ftw.nowplaying.NOW_PLAYING_DOCK_GAP
import com.vkpdeveloper.ftw.nowplaying.NOW_PLAYING_HEIGHT
import com.vkpdeveloper.ftw.nowplaying.rememberNowPlaying
import com.vkpdeveloper.ftw.homeline.HomeLine
import com.vkpdeveloper.ftw.homeline.HomeLineMenu
import com.vkpdeveloper.ftw.homeline.HomeLinePager
import com.vkpdeveloper.ftw.homeline.lineActions
import com.vkpdeveloper.ftw.homeline.rememberHomeLines
import com.vkpdeveloper.ftw.otp.OtpLine
import com.vkpdeveloper.ftw.otp.rememberHomeOtp
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.DockHandoff
import com.vkpdeveloper.ftw.analytics.Analytics
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTour
import com.vkpdeveloper.ftw.ui.compose.screens.home.TourStep
import com.vkpdeveloper.ftw.ui.compose.screens.home.PickApps
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.habits.HabitOnHome
import com.vkpdeveloper.ftw.habits.HabitDayMark
import com.vkpdeveloper.ftw.habits.HabitDisplayState
import com.vkpdeveloper.ftw.habits.HabitHomeHistory
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.GlanceBar
import com.vkpdeveloper.ftw.helper.GlancePart
import com.vkpdeveloper.ftw.helper.HealthSteps
import com.vkpdeveloper.ftw.helper.appUsagePermissionGranted
import com.vkpdeveloper.ftw.helper.expandNotificationDrawer
import com.vkpdeveloper.ftw.helper.getUserHandleFromString
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.helper.isEinkDisplay
import com.vkpdeveloper.ftw.helper.isPackageInstalled
import com.vkpdeveloper.ftw.helper.openAlarmApp
import com.vkpdeveloper.ftw.helper.openCalendar
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.tasks.TaskInputClassifier
import com.vkpdeveloper.ftw.tasks.TaskInputPlan
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TaskPlanner
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskLine
import com.vkpdeveloper.ftw.tasks.TaskLineParser
import com.vkpdeveloper.ftw.tasks.TaskWhen
import android.text.format.DateFormat
import com.vkpdeveloper.ftw.tips.LauncherTips
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.GestureLabels
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField
import com.vkpdeveloper.ftw.ui.compose.screens.settings.HabitNoteSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onNavigateToAppDrawer: (flag: Int, rename: Boolean) -> Unit,
    onDoubleTapToLock: () -> Unit,
    /** The Settings view; gets the padding that keeps it clear of the dock, and a way to replay the tour. */
    settings: @Composable (insets: PaddingValues, showTour: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val ui = remember { HomeUiState(prefs) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Observe ViewModel state
    val refreshTrigger by viewModel.refreshHome.observeAsStateNullable()
    val isDefault by viewModel.isFtwDefault.observeAsStateNullable()
    val homeAlignmentInt by viewModel.homeAppAlignment.observeAsStateNullable()
    val toggleDateTimeTick by viewModel.toggleDateTime.observeAsStateNullable()
    val screenTime by viewModel.screenTimeValue.observeAsStateNullable()
    val screenTimeEnabled = remember(refreshTrigger) { prefs.screenTimeEnabled }
    LaunchedEffect(refreshTrigger, screenTimeEnabled) {
        // Screen time is only drawn on the full home.
        if (!MINIMAL_HOME) viewModel.getTodaysScreenTime()
    }


    // Dock mode: aesthetic full-screen clock shown only while charging AND
    // physically held in landscape (detected via the accelerometer, since the
    // launcher activity itself never rotates). Disabled by default.
    val dockModeEnabled = remember(refreshTrigger) { prefs.dockModeEnabled }
    // The time, date and battery line at the top of Essentials.
    val timeLineOn = remember(refreshTrigger) { prefs.homeTimeLine }


    val coroutineScope = rememberCoroutineScope()

    // Essentials / Notifications / Tasks / Settings all live on this one
    // screen; the dock at the bottom switches between them.
    var homeView by rememberSaveable { mutableStateOf(HomeView.ESSENTIALS) }
    // Glass: home and Widgets keep the wallpaper sharp, like iOS; the pages of text blur it.
    com.vkpdeveloper.ftw.ui.compose.glass.BlurWallpaper(
        isGlass && homeView != HomeView.ESSENTIALS && homeView != HomeView.WIDGETS,
    )
    var editingHome by rememberSaveable { mutableStateOf(false) }
    // The same long-press, pill and Done on the Widgets view (Settings > Labs).
    var editingWidgets by rememberSaveable { mutableStateOf(false) }
    // Home was pressed while search or chat was on top: land where it asked, not on the saved view.
    remember {
        DockHandoff.pendingHomeView?.let { view ->
            DockHandoff.pendingHomeView = null
            homeView = view
            editingHome = false
            editingWidgets = false
        }
    }
    // On Tasks the dock's pill is a field for a new task; typing is its focus.
    // Read only in TaskDraftScope and in callbacks, so typing recomposes the dock alone.
    val taskDraftState = rememberSaveable { mutableStateOf("") }
    var taskDraft by taskDraftState
    // The task whose text is in the field for editing. What was being typed
    // before Edit is put back when editing ends.
    var editingTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingDate by rememberSaveable { mutableStateOf("") }
    var draftBeforeEdit by rememberSaveable { mutableStateOf("") }
    fun endTaskEdit() {
        if (editingTaskId == null) return
        editingTaskId = null
        taskDraft = draftBeforeEdit
        draftBeforeEdit = ""
    }
    val focusManager = LocalFocusManager.current
    var tourStep by remember {
        mutableStateOf(prefs.homeTourStep?.let { name -> TourStep.entries.firstOrNull { it.name == name } })
    }
    val goToTourStep = { step: TourStep? ->
        tourStep = step
        prefs.homeTourStep = step?.name
    }
    val endTour = { goToTourStep(null) }
    BackHandler(enabled = tourStep != null) { endTour() }
    val showTour = {
        homeView = HomeView.ESSENTIALS
        goToTourStep(TourStep.HOME)
    }
    val appList by viewModel.appList.observeAsStateNullable()
    // Read only in the dots, the Notifications view and the app sheet, so a notification never recomposes all of home.
    val notified = NotifiedApps.packages.collectAsStateWithLifecycle()
    var notificationAccess by remember { mutableStateOf(PermissionStatus.isNotificationListenerEnabled(context)) }
    ProfileStore.ensureLoaded(context)
    val profileState by ProfileStore.state.collectAsStateWithLifecycle()
    WidgetsLab.ensureLoaded(context)
    val widgetsOn by WidgetsLab.enabled.collectAsStateWithLifecycle()
    val dockViews = remember(profileState, widgetsOn) { profileState.active.dockViews(widgetsOn) }
    // Widgets update only while their page is shown and ftw is in front; starting
    // again hands them every update they missed. Keyed, never under an if: see the Compose slot gotcha.
    val widgetsShown = widgetsOn && homeView == HomeView.WIDGETS
    LifecycleStartEffect(widgetsShown) {
        val host = if (widgetsShown) WidgetsLab.host(context) else null
        host?.startListening()
        onStopOrDispose { host?.stopListening() }
    }

    // Pressing home while already home goes back to Essentials, like any launcher.
    DisposableEffect(context) {
        val activity = context as? ComponentActivity
        val listener = Consumer<Intent> {
            // Android redelivers HOME after some permission grants; that
            // must not throw the user out of Setup.
            if (PermissionFlowGuard.isActive) return@Consumer
            val view = DockHandoff.pendingHomeView ?: HomeView.ESSENTIALS
            DockHandoff.pendingHomeView = null
            focusManager.clearFocus()
            homeView = view
            ui.dockExpanded = false
            ui.sheetTarget = null
            ui.linkSheet = null
            ui.shortcutSheet = null
            ui.taskSheet = null
            ui.editPrompt = false
            editingHome = false
            editingWidgets = false
        }
        activity?.addOnNewIntentListener(listener)
        onDispose { activity?.removeOnNewIntentListener(listener) }
    }
    BackHandler(enabled = ui.dockTyping || ui.sheetTarget != null || ui.linkSheet != null || ui.shortcutSheet != null || ui.taskSheet != null || ui.dockExpanded || ui.editPrompt || editingHome || editingWidgets || homeView != HomeView.ESSENTIALS) {
        when {
            ui.taskSheet != null -> ui.taskSheet = null
            ui.dockTyping -> focusManager.clearFocus()
            editingHome -> editingHome = false
            editingWidgets -> editingWidgets = false
            ui.editPrompt -> ui.editPrompt = false
            ui.sheetTarget != null -> ui.sheetTarget = null
            ui.linkSheet != null -> ui.linkSheet = null
            ui.shortcutSheet != null -> ui.shortcutSheet = null
            ui.dockExpanded -> ui.dockExpanded = false
            else -> homeView = HomeView.ESSENTIALS
        }
    }

    // Leaving Settings re-reads Prefs into home and runs the seasonal
    // message check, as closing the old settings page did.
    var previousView by remember { mutableStateOf(homeView) }
    LaunchedEffect(homeView) {
        if (homeView != HomeView.WIDGETS) editingWidgets = false
        if (homeView != HomeView.TASKS) {
            focusManager.clearFocus()
            ui.dockTyping = false
            ui.taskSheet = null
            ui.laterOpen = false
            endTaskEdit()
        }
        if (previousView == HomeView.SETTINGS && homeView != HomeView.SETTINGS) {
            viewModel.refreshHome(true)
        }
        previousView = homeView
    }

    val navBottom = ComposeInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTop = ComposeInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Top edge of the dock; everything on the home surface stays above it.
    val dockTop = navBottom + DOCK_BOTTOM_MARGIN + DOCK_HEIGHT

    val homeAlignment = homeAlignmentInt ?: prefs.homeAlignment
    // Reading refreshTrigger here subscribes the composable to it, so any
    // prefs read (Essentials, alignment, etc.) re-runs when settings change.
    val savedEssentials = remember(refreshTrigger, appList) { Essentials.list(prefs) }
    LinkController.ensureLoaded(context)
    val savedLinks by LinkController.links.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { PinnedShortcuts.ensureLoaded(context) }
    val pinnedShortcuts by PinnedShortcuts.shortcuts.collectAsStateWithLifecycle()
    // A link or shortcut slot shows its current name, so a rename anywhere shows on home.
    // Until the app list has loaded, every app slot stays as saved.
    val loadedApps = appList?.takeIf { it.isNotEmpty() }
    val ownUser = remember { android.os.Process.myUserHandle().toString() }
    val essentials = remember(savedEssentials, savedLinks, pinnedShortcuts, loadedApps) {
        savedEssentials.mapNotNull { slot ->
            val linkId = slot.linkId
            when {
                linkId != null -> savedLinks.firstOrNull { it.id == linkId }?.let { slot.copy(label = it.name) }
                slot.isShortcut -> {
                    val pinned = pinnedShortcuts
                    // Unknown until read (and unreadable while FTW isn't home): keep the slot as saved.
                    if (pinned == null) slot
                    else pinned.firstOrNull { it.key == slot.pkg && it.user.toString() == slot.user }?.let { slot.copy(label = it.label) }
                }
                else -> slot.takeIf { loadedApps == null || Essentials.isInstalled(it, loadedApps, ownUser) }
            }
        }
    }
    // An uninstalled app, deleted link or removed shortcut leaves its slot behind; drop it so the rest close up.
    LaunchedEffect(savedEssentials, essentials) {
        val stale = savedEssentials.filter { saved -> essentials.none { it.slot == saved.slot } }
        if (stale.isNotEmpty()) {
            stale.sortedByDescending { it.slot }.forEach { Essentials.remove(prefs, it.slot) }
            viewModel.refreshHome(false)
        }
    }
    // Essentials is app names only for now: habits and tasks modes, the
    // clock, date, habit chips, screen time and glance bar stay wired but
    // are not drawn while MINIMAL_HOME is on.
    val homeContent = if (MINIMAL_HOME) Constants.HomeContent.APPS else remember(refreshTrigger) { prefs.homeContent }
    // The minimal home centres every list; the alignment settings come back with the rest.
    val bottomAlignment = !MINIMAL_HOME && remember(refreshTrigger) { prefs.homeBottomAlignment }
    val verticalGravity = if (bottomAlignment) Alignment.Bottom else Alignment.CenterVertically
    val horizontalAlignment = when {
        MINIMAL_HOME -> Alignment.CenterHorizontally
        homeAlignment == Gravity.START -> Alignment.Start
        homeAlignment == Gravity.END -> Alignment.End
        else -> Alignment.CenterHorizontally
    }
    val textAlign = when {
        MINIMAL_HOME -> TextAlign.Center
        homeAlignment == Gravity.START -> TextAlign.Start
        homeAlignment == Gravity.END -> TextAlign.End
        else -> TextAlign.Center
    }

    // The clock, date, glance bar and dock face. Only the dock face is left on
    // the minimal home, so with dock mode off there is nothing to keep fresh.
    val clockShown = !MINIMAL_HOME || dockModeEnabled
    // On a charger or not, from the battery broadcast; with none, not.
    fun syncCharging(onCharger: Boolean) {
        // Charger replugged: clear the session opt-out so the next
        // docking session honours the dock mode setting again.
        if (onCharger && !ui.dockCharging) ui.dockSessionDisabled = false
        ui.dockCharging = onCharger
    }
    // [battery] is the battery broadcast when one just arrived; otherwise the
    // sticky one is read, so the charger state is never older than this call.
    fun refreshClock(battery: Intent? = stickyBattery(context)) {
        if (!MINIMAL_HOME) ui.dateText = buildDateText(context, prefs)
        ui.timeText = buildTimeText(context)
        ui.dockSubtitle = buildDockSubtitle(context, battery)
        syncCharging(isOnCharger(battery))
    }
    // Recompute date text whenever date/time visibility changes or status bar pref changes
    LaunchedEffect(toggleDateTimeTick, prefs.dateTimeVisibility, prefs.showStatusBar) {
        if (clockShown) refreshClock()
    }

    // Time tick, battery changed, charger in or out, alarm changed. Only while
    // home is in front. Each start reads the charger again before home draws,
    // so a charger pulled out while the screen was off or home was behind
    // another app never leaves the bedside clock up; every minute's tick
    // reads it too, in case a broadcast went missing.
    LifecycleStartEffect(clockShown) {
        if (!clockShown) return@LifecycleStartEffect onStopOrDispose { }
        refreshClock()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                when (i?.action) {
                    Intent.ACTION_BATTERY_CHANGED -> refreshClock(i)
                    // Straight from the event: the sticky battery broadcast can
                    // lag it by a moment.
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        refreshClock()
                        syncCharging(false)
                    }
                    Intent.ACTION_POWER_CONNECTED -> {
                        refreshClock()
                        syncCharging(true)
                    }
                    else -> refreshClock()
                }
                if (!MINIMAL_HOME) {
                    ui.glanceParts = GlanceBar.buildParts(
                        context = context,
                        todaySpend = ui.todaySpend,
                        todaySteps = ui.todaySteps,
                    )
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
        }
        context.registerReceiver(receiver, filter)
        onStopOrDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    // Accelerometer listener for dock mode: only while dock mode is on, the
    // phone is on a charger and home is in front, so it costs nothing the rest
    // of the time (screen off overnight included). Decides "on its side" from
    // gravity; lying flat or standing up ends it. The last pose is kept while
    // home is away, so waking a docked phone shows the clock at once.
    LifecycleStartEffect(dockModeEnabled, ui.dockCharging) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (!dockModeEnabled || !ui.dockCharging || sensorManager == null || accel == null) {
            ui.dockLandscape = false
            return@LifecycleStartEffect onStopOrDispose { }
        }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val pose = BedsideClockRules.pose(event.values[0], event.values[1], event.values[2])
                ui.dockLandscape = BedsideClockRules.onSide(pose, ui.dockLandscape)
                // Right edge up (rotated counter-clockwise): the clock turns
                // +90° clockwise to read upright; left edge up is the mirror.
                when (pose) {
                    BedsideClockRules.Pose.SIDE_CLOCKWISE -> ui.dockClockwise = true
                    BedsideClockRules.Pose.SIDE_COUNTER_CLOCKWISE -> ui.dockClockwise = false
                    else -> Unit
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        onStopOrDispose { sensorManager.unregisterListener(listener) }
    }

    // Observe daily spend, for the glance bar the minimal home doesn't draw.
    LaunchedEffect(Unit) {
        if (MINIMAL_HOME) return@LaunchedEffect
        runCatching {
            SpentsDatabase.getInstance(context).spentsDao()
                .observeDailySpend(SpentsCalendar.today())
                .collect { total ->
                    ui.todaySpend = total
                    ui.glanceParts = GlanceBar.buildParts(
                        context = context,
                        todaySpend = total,
                        todaySteps = ui.todaySteps,
                    )
                }
        }
    }

    fun refreshSteps() {
        if (MINIMAL_HOME || !prefs.glanceShowSteps) {
            ui.todaySteps = null
            return
        }
        coroutineScope.launch {
            ui.todaySteps = runCatching { HealthSteps.readTodaySteps(context.applicationContext) }.getOrNull()
            ui.glanceParts = GlanceBar.buildParts(
                context = context,
                todaySpend = ui.todaySpend,
                todaySteps = ui.todaySteps,
            )
        }
    }

    LaunchedEffect(prefs.glanceShowSteps) { refreshSteps() }

    // Observe habits
    DisposableEffect(Unit) {
        val listener: () -> Unit = { ui.habitsRegistryTick++ }
        HabitsRegistry.listeners.add(listener)
        onDispose { HabitsRegistry.listeners.remove(listener) }
    }
    suspend fun reloadHabits(repo: HabitsRepository) {
        ui.habits = runCatching { repo.snapshotForHome() }.getOrDefault(emptyList())
        // The week of dots is only drawn by the full home's habits mode.
        if (!MINIMAL_HOME) ui.recentHabits = runCatching { repo.recentForHome() }.getOrDefault(emptyList())
    }
    LaunchedEffect(ui.habitsRegistryTick) {
        val repo = HabitsRepository(context.applicationContext)
        // Room emits the current value first, which doubles as the initial load.
        repo.observeChangeTicks().collect { reloadHabits(repo) }
    }

    // Observe today's tasks. `TasksRepository.changes` is app-wide, so edits
    // made anywhere (home, or the AI day-planning tools) land here too.
    val tasksRepo = remember(context) { TasksRepository(context.applicationContext) }
    // Timed tasks lead, earliest first; untimed ones keep the order they were added.
    val byTime = compareBy<TaskItem, String?>(nullsLast()) { it.time }
    suspend fun reloadTasks() {
        ui.tasksDay = TaskDay.today()
        ui.tasks = runCatching { tasksRepo.todayTasks() }.getOrDefault(emptyList()).sortedWith(byTime)
        ui.laterTasks = runCatching { tasksRepo.laterTasks() }.getOrDefault(emptyList())
            .map { (date, dayTasks) -> date to dayTasks.sortedWith(byTime) }
        ui.otherTasks = otherProfileTasks(context, tasksRepo)
    }
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    // "8/11" is read in the phone's own day and month order.
    val dayFirst = remember(context) {
        DateFormat.getDateFormatOrder(context).let { it.indexOf('d') < it.indexOf('M') }
    }

    // Whether the composer may hand a description of a day to the model. Checked
    // on opening Tasks and on resume there, rather than per keystroke, because it
    // involves reading stored credentials; a stale `false` only costs a local comma split.
    val taskPlanner = remember(context) { TaskPlanner(context.applicationContext) }
    val imeVisible = ComposeInsets.isImeVisible
    // The system spends the first back press hiding the keyboard without
    // telling us, so a keyboard going away is what ends typing a task.
    LaunchedEffect(imeVisible) {
        if (!imeVisible && ui.dockTyping) focusManager.clearFocus()
    }
    // The keyboard's edge, or the nav bar's when it is down. Read at layout, so
    // the keyboard sliding moves the dock without recomposing home every frame.
    // Follows the keyboard's own motion, which also rides out a cold Gboard
    // reporting the whole screen on its first show (the raw inset threw the
    // field to the top of the screen then).
    val keyboard = rememberKeyboardMotion()
    val navInsets = ComposeInsets.navigationBars
    val aboveKeyboard = Modifier.layout { measurable, constraints ->
        val bottom = navInsets.getBottom(this) + keyboard.lift(this)
        val placeable = measurable.measure(constraints.offset(vertical = -bottom))
        layout(placeable.width, placeable.height + bottom) { placeable.place(0, 0) }
    }
    val tasksOpen = homeView == HomeView.TASKS
    suspend fun checkTaskAi() {
        ui.taskAiAvailable = runCatching { taskPlanner.isAvailable() }.getOrDefault(false)
    }
    LaunchedEffect(tasksOpen) { if (tasksOpen) checkTaskAi() }

    /**
     * Route one composer submission. Short lines are added verbatim and never
     * touch the network; comma-separated ones split locally; only something
     * that reads like a description of a day is worth a model call, and if that
     * call fails the local split still lands so the typing isn't lost.
     */
    suspend fun addTypedTask(text: String, line: TaskLine?, readDays: Boolean) {
        val plan = TaskInputClassifier.classify(line?.text ?: text, ui.taskAiAvailable)
        val texts = when (plan) {
            is TaskInputPlan.Single -> listOf(plan.text)
            is TaskInputPlan.LocalSplit -> plan.texts
            is TaskInputPlan.AiSplit -> {
                // The model's output is never shown for editing — it is parsed
                // into tasks and added. A tick marks the moment they appear,
                // since the user is no longer looking at a field they submitted.
                ui.taskPlanning = true
                val planned = taskPlanner.plan(plan.text).getOrNull()?.takeIf { it.isNotEmpty() }
                ui.taskPlanning = false
                planned ?: plan.fallback
            }
        }
        val today = TaskDay.today()
        // A day typed on the line covers every task it splits into; tasks the
        // model wrote out are read one by one.
        val entries = texts.map { task ->
            when {
                line != null -> TaskLine(task, line.date, line.time)
                readDays && plan is TaskInputPlan.AiSplit -> TaskLineParser.parse(task, dayFirst = dayFirst)
                else -> TaskLine(task)
            }
        }
        val added = entries.filter { entry ->
            runCatching { tasksRepo.add(entry.text, entry.date ?: today, entry.time) }.getOrNull() != null
        }
        if (plan is TaskInputPlan.AiSplit && added.isNotEmpty()) context.hapticTick()
        if (added.isNotEmpty()) Analytics.use(context, Analytics.Feature.TASK_ADD, Analytics.Source.HOME)
        entries.firstOrNull { it !in added }?.let { missed ->
            val day = TaskWhen.day(missed.date ?: today, today)
            val max = TasksRepository.MAX_TASKS_PER_DAY
            context.showToast(context.resources.getQuantityString(R.plurals.tasks_day_full, max, day, max))
        }
        // Tasks for another day don't appear in today's list, so say where they went.
        val elsewhere = added.filter { (it.date ?: today) != today }
        if (elsewhere.isNotEmpty()) {
            val message = elsewhere.singleOrNull()
                ?.let { "Added to ${whereLabel(it.date!!, it.time, is24Hour)}" }
                ?: context.resources.getQuantityString(R.plurals.tasks_added_later, elsewhere.size, elsewhere.size)
            FtwToast.show(context, ToastMessage(message, action = "View", onAction = {
                focusManager.clearFocus()
                ui.laterOpen = true
            }))
        }
    }
    LaunchedEffect(tasksRepo) {
        // StateFlow replays its current value, so the first collection doubles
        // as the initial load; no separate priming read is needed.
        TasksRepository.changes.collect { reloadTasks() }
    }
    // A switch swaps Essentials, ink, tasks and habits under home. The first
    // profile seen needs nothing: everything above has just loaded for it.
    var loadedProfile by remember { mutableStateOf(profileState.activeId) }
    LaunchedEffect(profileState.activeId) {
        if (profileState.activeId == loadedProfile) return@LaunchedEffect
        loadedProfile = profileState.activeId
        viewModel.refreshHome(false)
        reloadTasks()
        ui.habits = runCatching { HabitsRepository(context.applicationContext).snapshotForHome() }.getOrDefault(emptyList())
    }
    LaunchedEffect(dockViews) {
        if (homeView !in dockViews) homeView = HomeView.ESSENTIALS
    }
    // Drawer search's "App lock" result. Settings takes it from here.
    val appLockRequested by viewModel.openAppLock.collectAsStateWithLifecycle()
    LaunchedEffect(appLockRequested) {
        if (appLockRequested) homeView = HomeView.SETTINGS
    }
    // Any other ftw setting from drawer search.
    val settingsPaneRequested by viewModel.openSettingsPane.collectAsStateWithLifecycle()
    LaunchedEffect(settingsPaneRequested) {
        if (settingsPaneRequested != null) homeView = HomeView.SETTINGS
    }
    // The assistant's Connect chip. Settings opens its AI page from here.
    val assistantHandoff by com.vkpdeveloper.ftw.assistant.AssistantHandoff.pending.collectAsStateWithLifecycle()
    LaunchedEffect(assistantHandoff) {
        if (
            assistantHandoff == com.vkpdeveloper.ftw.assistant.AssistantHandoff.AI_SETTINGS ||
            assistantHandoff == com.vkpdeveloper.ftw.assistant.AssistantHandoff.AI_SCOPES ||
            assistantHandoff == com.vkpdeveloper.ftw.assistant.AssistantHandoff.COMPUTERS_SETTINGS ||
            assistantHandoff == com.vkpdeveloper.ftw.assistant.AssistantHandoff.PAIR_COMPUTER ||
            assistantHandoff == com.vkpdeveloper.ftw.assistant.AssistantHandoff.UPDATE_INSTALL
        ) {
            homeView = HomeView.SETTINGS
        }
    }
    // Rules wait while a task is being typed.
    LaunchedEffect(ui.dockTyping) { ProfileAuto.setTyping(context, ui.dockTyping) }

    // React to lifecycle resume — populate screen, status bar, default launcher check.
    // The first resume arrives with the first composition, whose effects above
    // have just loaded tasks and habits, so it skips those.
    val tasksOpenNow by rememberUpdatedState(tasksOpen)
    DisposableEffect(lifecycleOwner) {
        var firstResume = true
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val first = firstResume
                firstResume = false
                ProfileAuto.evaluate(context)
                // Picks up installs, uninstalls and renames made while away.
                viewModel.getAppList()
                notificationAccess = PermissionStatus.isNotificationListenerEnabled(context)
                // After an app update the system can leave the listener unbound
                // even though access is still granted.
                if (notificationAccess && !NotifiedApps.connected) {
                    runCatching {
                        android.service.notification.NotificationListenerService.requestRebind(
                            android.content.ComponentName(
                                context,
                                com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService::class.java,
                            )
                        )
                    }
                }
                if (prefs.showStatusBar) showStatusBar(context) else hideStatusBar(context)
                if (!MINIMAL_HOME) {
                    // Refresh glance parts on every resume so battery/alarm stay current
                    ui.glanceParts = GlanceBar.buildParts(
                        context = context,
                        todaySpend = ui.todaySpend,
                        todaySteps = ui.todaySteps,
                    )
                    refreshSteps()
                }
                // Edits anywhere arrive through `TasksRepository.changes`; a new
                // day needs a re-read, since `todayTasks()` performs the rollover.
                if (!first && ui.tasksDay != TaskDay.today()) coroutineScope.launch { reloadTasks() }
                // Re-checked here so connecting AI in Settings and coming
                // straight back changes what the composer offers.
                if (!first && tasksOpenNow) coroutineScope.launch { checkTaskAi() }
                // Decide whether to surface today's launcher tip. Only fires
                // when (a) the user hasn't muted tips, (b) it's daytime
                // locally, and (c) we haven't already shown one today.
                // The home tour is enough for day one: count it as today's tip.
                if (tourStep != null) markTipShownToday(prefs)
                if (!ui.tipShown && shouldShowTipNow(prefs)) {
                    val tips = LauncherTips.SHOWN
                    if (tips.isNotEmpty()) {
                        markTipShownToday(prefs)
                        ui.tipCursor = prefs.tipIndex.coerceIn(0, tips.size - 1)
                        ui.tipShown = true
                    }
                }
                // Auto-pull: detect external changes to config.json / habit.json.
                // Each check walks the storage folder, so quick trips out and back skip it.
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastExternalPullAt >= EXTERNAL_PULL_GAP_MS) {
                    lastExternalPullAt = now
                    coroutineScope.launch {
                        val configPulled = AppConfigStore.refreshIfChanged(context) != null
                        // Settings in the file land on home the way leaving Settings does.
                        if (configPulled) viewModel.refreshHome(true)
                        val repo = HabitsRepository(context.applicationContext)
                        val habitsPulled = repo.hasExternalChanges()
                        if (habitsPulled) repo.importFromDisk()
                        if (configPulled || habitsPulled) reloadHabits(repo)
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // Deep mode. Read again on every start and end, wherever it came from.
    val deepModeTick by DeepModeManager.changes.collectAsStateWithLifecycle()
    val deepModeActive = remember(refreshTrigger, deepModeTick) { DeepModeManager.isActive(context) }
    val deepModeTimeUp = remember(refreshTrigger, deepModeTick) { DeepModeManager.timeUp(context) }
    // Drafts live here, not in the sheets, so Back or a tap outside never loses what was typed.
    var deepGoalDraft by rememberSaveable { mutableStateOf("") }
    var deepMinutes by rememberSaveable { mutableIntStateOf(DeepModeManager.defaultMinutes(context)) }
    var deepNoteDraft by rememberSaveable { mutableStateOf("") }
    var deepStartSheet by rememberSaveable { mutableStateOf(false) }
    var deepEndSheet by rememberSaveable { mutableStateOf(false) }
    // Started from the Tasks view's Focus pill, so the end comes back there.
    var deepFromTasks by rememberSaveable { mutableStateOf(false) }
    // This week's focus total, shown once on the Tasks view after a session.
    var focusNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(focusNote) {
        if (focusNote != null) {
            delay(FOCUS_NOTE_KEPT_MS)
            focusNote = null
        }
    }
    LaunchedEffect(deepStartSheet) {
        // A fresh start picks the default length, which Settings > Focus may have changed.
        if (deepStartSheet && deepGoalDraft.isEmpty()) deepMinutes = DeepModeManager.defaultMinutes(context)
    }
    LaunchedEffect(deepModeActive) {
        if (!deepModeActive) {
            deepEndSheet = false
            if (deepFromTasks) {
                deepFromTasks = false
                homeView = HomeView.TASKS
            }
            return@LaunchedEffect
        }
        // Home is only the session while it runs.
        homeView = HomeView.ESSENTIALS
        ui.dockExpanded = false
        ui.editPrompt = false
        editingHome = false
        editingWidgets = false
        deepStartSheet = false
    }

    val openSearch = {
        ui.dockExpanded = false
        ui.editPrompt = false
        onNavigateToAppDrawer(Constants.FLAG_LAUNCH_APP, false)
    }

    // While the task composer is up, the home surface stops acting on swipes and
    // taps entirely. Otherwise the smallest drag while typing — reaching for a
    // key, scrolling the field — reads as a full swipe, opens the app drawer,
    // and takes the half-typed text with it.
    val lineGapPx = with(LocalDensity.current) { 20.dp.toPx() }
    val rootGestures = remember(prefs, ui.taskComposing, ui.dockTyping, homeView, ui.dockExpanded, ui.sheetTarget, ui.linkSheet, ui.shortcutSheet, ui.editPrompt, editingHome, editingWidgets, profileState, deepModeActive) {
        if (deepModeActive) {
            FtwGestures(
                onDoubleClick = onDoubleTapToLock,
                onSwipeDown = { expandNotificationDrawer(context) },
                labels = GestureLabels(doubleClick = "Lock phone", swipeDown = "Show notifications"),
                label = "Home",
            )
        } else if (ui.taskComposing || editingHome || editingWidgets) {
            FtwGestures()
        } else if (ui.dockTyping) {
            // A tap outside the field puts the keyboard away; nothing else fires.
            FtwGestures(onClick = { focusManager.clearFocus() })
        } else if (homeView == HomeView.SETTINGS) {
            // Settings rows own every touch; only a tap outside closes the dock.
            FtwGestures(onClick = { if (ui.dockExpanded) ui.dockExpanded = false })
        } else {
            FtwGestures(
                onClick = {
                    when {
                        ui.editPrompt -> ui.editPrompt = false
                        ui.dockExpanded -> ui.dockExpanded = false
                    }
                },
                onDoubleClick = onDoubleTapToLock,
                // Only on Essentials and Widgets: in the lists a long-press means an app.
                onLongClick = if (homeView != HomeView.ESSENTIALS && homeView != HomeView.WIDGETS) null else {
                    {
                        ui.dockExpanded = false
                        ui.editPrompt = true
                        context.hapticTick()
                    }
                },
                // Swipe up opens search, as on most launchers. Pages that scroll keep
                // the drag and open it from a pull past their end (AppNameList, WidgetsPage).
                onSwipeUp = if (ui.sheetTarget != null || ui.linkSheet != null || ui.shortcutSheet != null) null else openSearch,
                // With the app sheet up, a swipe down belongs to the sheet.
                onSwipeDown = if (ui.sheetTarget != null || ui.linkSheet != null || ui.shortcutSheet != null) null else {
                    {
                        Analytics.use(context, Analytics.Feature.NOTIFICATIONS_PULL, Analytics.Source.HOME)
                        expandNotificationDrawer(context)
                    }
                },
                // Sideways moves between profiles, when there is more than one.
                onSwipeLeft = if (!profileState.multiple) null else {
                    { context.hapticTick(); ProfileAuto.switchManually(context, profileState.neighbour(1).id, Analytics.Source.HOME) }
                },
                onSwipeRight = if (!profileState.multiple) null else {
                    { context.hapticTick(); ProfileAuto.switchManually(context, profileState.neighbour(-1).id, Analytics.Source.HOME) }
                },
                // The home line pages sideways itself, and the dock below it has its
                // own gestures: profile swipes start above both, with 20dp to spare
                // over the line. With no line, the dock's top is the edge.
                sidewaysAbove = {
                    val line = ui.lineBounds?.takeIf { ui.lineShown }
                    line?.let { it.top - lineGapPx } ?: ui.dockBounds?.top ?: Float.POSITIVE_INFINITY
                },
                labels = HOME_GESTURE_LABELS,
                label = "Home",
            )
        }
    }

    val glass = isGlass
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Glass: see-through, so the wallpaper behind home (HomeFragment's GlassScaffold) shows.
            .then(if (glass) Modifier else Modifier.background(Color.Black))
            // The day's tip goes with the next tap or swipe, wherever it lands.
            .onNextGesture(ui.tipLineShown) { dismissTip(prefs, ui) }
            // A surface: TalkBack offers its gestures as actions on "Home", never as one big button.
            .ftwGestures(rootGestures.copy(surface = true))
    ) {
        // Dock mode is active only when enabled, charging, and the phone is
        // physically in landscape. If the system already rotated the UI to
        // landscape (e.g. a tablet with auto-rotate), the canvas is landscape
        // so the clock needs no rotation; otherwise the activity stayed
        // portrait and we rotate the clock ±90° to sit upright for the viewer.
        val dockActive = BedsideClockRules.shows(
            enabled = dockModeEnabled,
            onCharger = ui.dockCharging,
            onSide = ui.dockLandscape,
            hiddenThisCharge = ui.dockSessionDisabled,
        )
        // Coming on, check the charger once more right away, so the clock never
        // rests on a battery reading from before the screen went off.
        LaunchedEffect(dockActive) { if (dockActive) refreshClock() }
        // dockActive flips instantly; dockAlpha animates so the dock face and
        // the home content crossfade instead of hard-cutting. Home blocks fade
        // by homeContentAlpha, the dock face fades in by dockAlpha. Off the
        // charger it goes at once rather than fading: the clock has no reason
        // to linger once the phone has left its stand.
        // The fades below are State, read only inside graphicsLayer and layout
        // blocks, so a running fade redraws without recomposing all of home.
        val dockAlpha = animateFloatAsState(
            targetValue = if (dockActive) 1f else 0f,
            animationSpec = if (ui.dockCharging) tween<Float>(durationMillis = DOCK_FADE_MS) else snap<Float>(),
            label = "dockAlpha",
        )
        // Every Essentials element checks and applies homeContentAlpha, so
        // folding the view switch into it crossfades Essentials in and out
        // with no per-element changes.
        val essentialsAlpha = animateFloatAsState(
            targetValue = if (homeView == HomeView.ESSENTIALS) 1f else 0f,
            animationSpec = tween(durationMillis = VIEW_FADE_MS),
            label = "essentialsAlpha",
        )
        val homeContentAlpha = remember { derivedStateOf { (1f - dockAlpha.value) * essentialsAlpha.value } }
        val homeContentShown by remember { derivedStateOf { homeContentAlpha.value > 0f } }
        val dockFaceShown by remember { derivedStateOf { dockAlpha.value > 0f } }
        val homeLines = rememberHomeLines(rememberNowPlaying())
        val hasLines by remember { derivedStateOf { homeLines.value.lines.isNotEmpty() } }
        var lineMenu by remember { mutableStateOf<HomeLine?>(null) }
        // Essentials and the hint above the dock move up while the line is there.
        val nowPlayingRoom = animateDpAsState(
            targetValue = if (hasLines && !dockActive) NOW_PLAYING_HEIGHT else 0.dp,
            label = "nowPlayingRoom",
        )
        val homeOtp = rememberHomeOtp()
        val uiAlreadyLandscape =
            LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val dockClockRotation = when {
            uiAlreadyLandscape -> 0f
            ui.dockClockwise -> 90f
            else -> -90f
        }

        // Date / time header. Hidden while the task composer is open: the
        // keyboard leaves the task column barely taller than the list itself, so
        // a bottom-aligned list grows up into the clock's fixed 56dp band and
        // the two overlap. The clock is the thing you can spare for the moment
        // you're typing.
        if (!MINIMAL_HOME && homeContentShown && !ui.taskComposing && !deepModeActive && prefs.dateTimeVisibility != Constants.DateTime.OFF) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .padding(top = 56.dp)
                    .fillMaxWidth()
                    .fadeAlpha { homeContentAlpha.value },
                horizontalAlignment = horizontalAlignment,
            ) {
                if (Constants.DateTime.isTimeVisible(prefs.dateTimeVisibility)) {
                    CountUpClock(
                        time = ui.timeText,
                        modifier = Modifier.ftwGestures(
                            FtwGestures(
                                onClick = { openClock(context, prefs, viewModel) },
                                onLongClick = {
                                    onNavigateToAppDrawer(Constants.FLAG_SET_CLOCK_APP, false)
                                    prefs.clockAppPackage = ""
                                    prefs.clockAppClassName = ""
                                    prefs.clockAppUser = ""
                                },
                            )
                        ),
                    )
                }
                if (Constants.DateTime.isDateVisible(prefs.dateTimeVisibility)) {
                    FtwText(
                        text = ui.dateText,
                        glow = !glass,
                        style = if (glass) FtwTheme.typography.dateText.copy(shadow = GLASS_LIFT) else FtwTheme.typography.dateText,
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .ftwGestures(
                                FtwGestures(
                                    onClick = { openCalendarApp(context, prefs, viewModel) },
                                    onLongClick = {
                                        onNavigateToAppDrawer(Constants.FLAG_SET_CALENDAR_APP, false)
                                        prefs.calendarAppPackage = ""
                                        prefs.calendarAppClassName = ""
                                        prefs.calendarAppUser = ""
                                    },
                                )
                            ),
                    )
                }
                if (ui.habits.isNotEmpty() && !deepModeActive && homeContent != Constants.HomeContent.HABITS) {
                    val view = LocalView.current
                    // Wraps instead of running off the edge once three or more
                    // habits (or one long name) no longer fit on a single line.
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp, horizontalAlignment),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ui.habits.forEach { item ->
                            HabitChip(
                                item = item,
                                onTap = {
                                    if (item.display.canTapToday) {
                                        if (!item.display.isDoneToday) {
                                            view.performHapticFeedback(
                                                if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                                                else HapticFeedbackConstants.CONTEXT_CLICK
                                            )
                                        }
                                        coroutineScope.launch {
                                            runCatching {
                                                HabitsRepository(context.applicationContext)
                                                    .markToday(item.definition.id)
                                            }.onSuccess { state ->
                                                if (state?.isDoneToday == true) Analytics.use(context, Analytics.Feature.HABIT_DONE, Analytics.Source.HOME)
                                                HabitMilestones.celebrate(context, item.definition.id, item.definition.name, item.display.isDoneToday, state)
                                                if (state?.isDoneToday == true && item.definition.askHowItWent) {
                                                    ui.howItWentHabit = item.definition.id to item.definition.name
                                                }
                                            }
                                        }
                                    }
                                },
                                onLongPress = {
                                    if (item.display.isDoneToday) {
                                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                        coroutineScope.launch {
                                            runCatching {
                                                HabitsRepository(context.applicationContext)
                                                    .unmarkToday(item.definition.id)
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        // Screen time (top right or top left depending on alignment)
        if (!MINIMAL_HOME && homeContentShown && !deepModeActive && screenTimeEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && context.appUsagePermissionGranted()) {
            screenTime?.let { st ->
                FtwText(
                    text = st,
                    glow = true,
                    style = FtwTheme.typography.textSmall,
                    modifier = Modifier
                        .align(if (homeAlignment == Gravity.END) Alignment.TopStart else Alignment.TopEnd)
                        .padding(horizontal = 10.dp)
                        .padding(top = if (prefs.dateTimeVisibility == Constants.DateTime.DATE_ONLY) 45.dp else 72.dp)
                        .padding(10.dp)
                        .fadeAlpha { homeContentAlpha.value }
                        .ftwGestures(
                            FtwGestures(onClick = { openScreenTimeDigitalWellbeing(context) })
                        ),
                )
            }
        }

        // The assistant's "End on home" chip opens the end sheet directly.
        LaunchedEffect(assistantHandoff, deepModeActive) {
            if (assistantHandoff != com.vkpdeveloper.ftw.assistant.AssistantHandoff.DEEP_MODE_END) return@LaunchedEffect
            com.vkpdeveloper.ftw.assistant.AssistantHandoff.consume(com.vkpdeveloper.ftw.assistant.AssistantHandoff.DEEP_MODE_END)
            if (deepModeActive) deepEndSheet = true
        }
        val deepModeLifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(deepModeLifecycleOwner) {
            val endObserver = androidx.lifecycle.Observer<Unit?> {
                if (DeepModeManager.isActive(context)) deepEndSheet = true
            }
            val startObserver = androidx.lifecycle.Observer<Unit?> {
                if (!DeepModeManager.isActive(context)) deepStartSheet = true
            }
            viewModel.showDeepModeEndDialog.observe(deepModeLifecycleOwner, endObserver)
            viewModel.showDeepModeStartSheet.observe(deepModeLifecycleOwner, startObserver)
            onDispose {
                viewModel.showDeepModeEndDialog.removeObserver(endObserver)
                viewModel.showDeepModeStartSheet.removeObserver(startObserver)
            }
        }
        val deepModeAlpha = animateFloatAsState(
            targetValue = if (deepModeActive) 1f else 0f,
            animationSpec = tween(durationMillis = 400),
            label = "deepModeAlpha",
        )
        val appsAlpha = animateFloatAsState(
            targetValue = if (deepModeActive) 0f else 1f,
            animationSpec = tween(durationMillis = 400),
            label = "appsAlpha",
        )

        val deepModeShown by remember { derivedStateOf { deepModeAlpha.value > 0f } }
        if (homeContentShown && (deepModeActive || deepModeShown)) {
            val goal = remember(refreshTrigger, deepModeTick) { prefs.deepModeGoal }
            val endsAt = remember(refreshTrigger, deepModeTick) { DeepModeManager.endsAt(context) }
            if (endsAt != null) {
                DeepModeActive(
                    goal = goal,
                    endsAt = endsAt,
                    bottomInset = navBottom,
                    onDue = { DeepModeManager.endIfDue(context) },
                    onEnd = {
                        context.hapticTick()
                        deepEndSheet = true
                    },
                    modifier = Modifier.fadeAlpha { deepModeAlpha.value * homeContentAlpha.value },
                )
            }
        }

        fun deepModeSaved(minutes: Int?) {
            deepNoteDraft = ""
            FtwToast.show(
                context,
                if (minutes != null && minutes > 0) ToastMessage(text = "Saved ", bold = "$minutes min of deep work")
                else ToastMessage(text = "Session saved"),
            )
            if (minutes != null && minutes > 0) {
                coroutineScope.launch {
                    focusNote = FocusWeek.line(runCatching { DeepModeManager.minutesThisWeek(context) }.getOrDefault(0))
                }
            }
        }

        if (deepStartSheet && !deepModeActive) {
            DeepModeStartSheet(
                goal = deepGoalDraft,
                onGoalChange = { deepGoalDraft = it },
                minutes = deepMinutes,
                onMinutesChange = { deepMinutes = it },
                onDismiss = {
                    deepStartSheet = false
                    deepFromTasks = false
                },
                onStart = { minutes ->
                    if (DeepModeManager.enable(context, deepGoalDraft, minutes)) {
                        deepStartSheet = false
                        deepGoalDraft = ""
                    }
                },
                onEditApps = {
                    deepStartSheet = false
                    deepFromTasks = false
                    viewModel.openSettingsPane.value = SettingsPane.FOCUS_APPS
                },
            )
        }

        if (deepEndSheet && deepModeActive) {
            val endsAt = remember(deepModeTick) { DeepModeManager.endsAt(context) ?: 0L }
            val early = DeepModeTime.minutesLeft(endsAt, System.currentTimeMillis())
            DeepModeEndSheet(
                title = "End $early min early?",
                goal = prefs.deepModeGoal,
                note = deepNoteDraft,
                onNoteChange = { deepNoteDraft = it },
                // Keeping on is the easy tap; ending early is the quiet one.
                ghost = "End",
                solid = "Keep going",
                onGhost = {
                    deepEndSheet = false
                    deepModeSaved(DeepModeManager.endNow(context, deepNoteDraft))
                },
                onSolid = { deepEndSheet = false },
                onDismiss = { deepEndSheet = false },
            )
        } else if (deepModeTimeUp != null && !deepModeActive) {
            DeepModeEndSheet(
                title = "Time's up",
                goal = deepModeTimeUp.goal,
                note = deepNoteDraft,
                onNoteChange = { deepNoteDraft = it },
                ghost = "10 more minutes",
                solid = "Finish",
                onGhost = { DeepModeManager.extend(context) },
                onSolid = { deepModeSaved(DeepModeManager.finishTimeUp(context, deepNoteDraft)) },
                // The session is saved already; closing finishes it and keeps any note.
                onDismiss = { deepModeSaved(DeepModeManager.finishTimeUp(context, deepNoteDraft)) },
            )
        }

        ui.howItWentHabit?.let { (habitId, habitName) ->
            HabitNoteSheet(
                habitName = habitName,
                onDismiss = { ui.howItWentHabit = null },
                onSave = { note ->
                    ui.howItWentHabit = null
                    coroutineScope.launch {
                        runCatching {
                            HabitsRepository(context.applicationContext)
                                .saveHowItWentNote(habitId, note)
                        }
                    }
                },
            )
        }

        if (homeContentShown && !deepModeActive && homeContent == Constants.HomeContent.APPS) {
            if (essentials.isEmpty()) {
                HomeEmptyState(
                    icon = R.drawable.ic_hi_essentials,
                    title = "Nothing on Home yet",
                    action = "Find apps",
                    onAction = { ui.pickingApps = true },
                    actionModifier = Modifier.onGloballyPositioned { ui.findAppsBounds = it.boundsInRoot() },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fadeAlpha { appsAlpha.value * homeContentAlpha.value },
                )
            } else {
                ReorderableColumn(
                    items = essentials,
                    keyOf = { it.pkg to it.user },
                    editing = editingHome,
                    onReorder = { order ->
                        Essentials.reorder(prefs, order)
                        viewModel.refreshHome(false)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp)
                        .padding(top = 112.dp, bottom = dockTop + 48.dp)
                        .padBottom { nowPlayingRoom.value }
                        .fadeAlpha { appsAlpha.value * homeContentAlpha.value },
                    verticalArrangement = if (bottomAlignment) Arrangement.Bottom else Arrangement.Center,
                    horizontalAlignment = horizontalAlignment,
                    // The pill drawn while editing takes 6dp of the gap above and below each name.
                    rowSpacing = APP_ROW_PADDING - 6.dp,
                    header = {
                        if (editingHome) {
                            FtwText(
                                text = "Drag to reorder",
                                style = FtwTheme.typography.textSmall,
                                alpha = 0.55f,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    },
                    footer = {
                        if (editingHome && essentials.size < Essentials.MAX) {
                            val addPress = remember { MutableInteractionSource() }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .padding(vertical = APP_ROW_PADDING - 6.dp)
                                    .homePress(addPress)
                                    .homeSurface()
                                    .clickable(interactionSource = addPress, indication = homeIndication(), role = Role.Button) { ui.pickingApps = true }
                                    .padding(horizontal = 18.dp, vertical = 12.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_hi_plus),
                                    contentDescription = null,
                                    tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                FtwText(text = "Add app", style = FtwTheme.typography.textSmallBold)
                            }
                        }
                    },
                ) { app, index, rowModifier ->
                    Box(
                        modifier = rowModifier
                            .then(
                                if (index == 0) Modifier.onGloballyPositioned { ui.firstNameBounds = it.boundsInRoot() }
                                else Modifier,
                            )
                            .then(if (editingHome) Modifier else Modifier.ftwGestures(
                                FtwGestures(
                                    onClick = {
                                        val link = app.linkId?.let { id -> savedLinks.firstOrNull { it.id == id } }
                                        Analytics.use(
                                            context,
                                            when {
                                                link != null -> Analytics.Feature.LINK
                                                app.isShortcut -> Analytics.Feature.PINNED_SHORTCUT
                                                else -> Analytics.Feature.APP_OPEN
                                            },
                                            Analytics.Source.HOME,
                                        )
                                        when {
                                            link != null -> LinkOpener.open(context, link)
                                            app.isShortcut -> PinnedShortcuts.find(app.pkg, app.user)
                                                ?.let { PinnedShortcuts.open(context, it) }
                                                ?: context.showToast("Couldn't open ${app.label}")
                                            else -> homeAppClicked(context, viewModel, prefs, app.slot)
                                        }
                                    },
                                    onLongClick = {
                                        val link = app.linkId?.let { id -> savedLinks.firstOrNull { it.id == id } }
                                        val shortcut = if (app.isShortcut) PinnedShortcuts.find(app.pkg, app.user) else null
                                        if (link != null) {
                                            ui.linkSheet = link
                                        } else if (shortcut != null) {
                                            ui.shortcutSheet = shortcut
                                        } else if (app.isShortcut) {
                                            context.showToast("Make CalmOS your home app first")
                                        } else {
                                            ui.sheetTarget = AppSheetTarget(
                                                app = AppModel(
                                                    app.label,
                                                    null,
                                                    app.pkg,
                                                    app.className,
                                                    false,
                                                    getUserHandleFromString(context, app.user),
                                                ),
                                                essentialSlot = app.slot,
                                                fromEssentials = true,
                                            )
                                        }
                                    },
                                    onSwipeDown = { expandNotificationDrawer(context) },
                                    labels = GestureLabels(click = "Open", longClick = "Options"),
                                )
                            ))
                            .padding(horizontal = 18.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FtwText(
                                text = app.label,
                                glow = true,
                                style = FtwTheme.typography.appName,
                                textAlign = textAlign,
                            )
                            if (editingHome) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_hi_close),
                                    contentDescription = "Remove ${app.label}",
                                    tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                                    // 48dp to touch around the same 18dp mark, about as far from the name as before.
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            Essentials.remove(prefs, app.slot)
                                            viewModel.refreshHome(false)
                                        }
                                        .padding(15.dp)
                                        .size(18.dp),
                                )
                            }
                        }
                        // Hangs left of the name, out in the row's 18dp side padding
                        // with an 8dp gap, so the name stays lined up with the rows
                        // that have no dot. Alignment alone would put it on the first letter.
                        if (!editingHome) {
                            NotifiedDot(app.pkg, notified, Modifier.align(Alignment.CenterStart).offset(x = (-14).dp))
                        }
                    }
                }
            }
        }

        if (homeContentShown && !deepModeActive && homeContent == Constants.HomeContent.HABITS && ui.recentHabits.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp)
                    .padding(top = 112.dp, bottom = dockTop + 54.dp)
                    .fadeAlpha { appsAlpha.value * homeContentAlpha.value },
                verticalArrangement = if (bottomAlignment) Arrangement.Bottom else Arrangement.Center,
                horizontalAlignment = horizontalAlignment,
            ) {
                ui.recentHabits.forEach { item ->
                    HabitHistoryRow(
                        item = item,
                        horizontalAlignment = horizontalAlignment,
                        onTap = {
                            if (item.display.canTapToday) {
                                coroutineScope.launch {
                                    runCatching {
                                        HabitsRepository(context.applicationContext)
                                            .markToday(item.definition.id)
                                    }.onSuccess { state ->
                                        if (state?.isDoneToday == true) Analytics.use(context, Analytics.Feature.HABIT_DONE, Analytics.Source.HOME)
                                        HabitMilestones.celebrate(context, item.definition.id, item.definition.name, item.display.isDoneToday, state)
                                        if (state?.isDoneToday == true && item.definition.askHowItWent) {
                                            ui.howItWentHabit = item.definition.id to item.definition.name
                                        }
                                    }
                                }
                            }
                        },
                        onLongPress = {
                            if (item.display.isDoneToday) {
                                coroutineScope.launch {
                                    runCatching {
                                        HabitsRepository(context.applicationContext)
                                            .unmarkToday(item.definition.id)
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }

        if (homeContentShown && !deepModeActive && homeContent == Constants.HomeContent.TASKS) {
            HomeTasksColumn(
                tasks = ui.tasks,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp)
                    // The 112dp band exists to clear the clock; with the clock
                    // hidden for composing, the list gets that space back
                    // instead of being squeezed against the keyboard.
                    .padding(top = if (ui.taskComposing) 24.dp else 112.dp, bottom = if (ui.taskComposing) 78.dp else dockTop + 54.dp)
                    .fadeAlpha { appsAlpha.value * homeContentAlpha.value },
                bottomAligned = bottomAlignment,
                horizontalAlignment = horizontalAlignment,
                textAlign = textAlign,
                aiAvailable = ui.taskAiAvailable,
                planning = ui.taskPlanning,
                composing = ui.taskComposing,
                onComposingChange = { ui.taskComposing = it },
                onToggle = { task ->
                    coroutineScope.launch {
                        runCatching { tasksRepo.setDone(task.id, !task.done) }.onSuccess { if (!task.done) Analytics.use(context, Analytics.Feature.TASK_DONE, Analytics.Source.HOME) }
                    }
                },
                onDelete = { task ->
                    coroutineScope.launch { runCatching { tasksRepo.delete(task.id) } }
                },
                onAdd = { text ->
                    coroutineScope.launch { addTypedTask(text, line = null, readDays = false) }
                },
            )
        }

        // Glance bar — native Compose icons + draggable
        if (!MINIMAL_HOME && homeContentShown && !deepModeActive && ui.glanceParts.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = dockTop + 8.dp)
                    .fadeAlpha { homeContentAlpha.value }
                    .offset { IntOffset(ui.glanceOffsetX.roundToInt(), ui.glanceOffsetY.roundToInt()) }
                    .pointerInput(Unit) {
                        // Low-level handler: consume DOWN immediately so the outer
                        // ftwGestures cannot race with this drag (it uses
                        // awaitFirstDown(requireUnconsumed=false) but only
                        // accumulates unconsumed moves, so consuming everything
                        // here keeps it neutral).
                        awaitPointerEventScope {
                            while (true) {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                var lastPosition = down.position
                                var moved = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                        ?: break
                                    change.consume()
                                    if (change.pressed) {
                                        val delta = change.position - lastPosition
                                        ui.glanceOffsetX += delta.x
                                        ui.glanceOffsetY += delta.y
                                        lastPosition = change.position
                                        moved = true
                                    } else {
                                        if (moved) {
                                            prefs.glanceBarOffsetX = ui.glanceOffsetX
                                            prefs.glanceBarOffsetY = ui.glanceOffsetY
                                        }
                                        break
                                    }
                                }
                            }
                        }
                    }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ui.glanceParts.forEachIndexed { index, part ->
                    if (index > 0) {
                        FtwText(
                            text = "  ·  ",
                            glow = true,
                            style = FtwTheme.typography.textSmall,
                            alpha = 0.4f,
                        )
                    }
                    part.iconRes?.let { iconRes ->
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                    }
                    FtwText(
                        text = part.text,
                        glow = true,
                        style = FtwTheme.typography.textSmall,
                        alpha = 0.6f,
                    )
                }
            }
        }

        // Tasks and Notifications fade in where Essentials fades out.
        AnimatedVisibility(
            visible = homeView == HomeView.TASKS && !dockActive,
            enter = fadeIn(tween(VIEW_FADE_MS)),
            exit = fadeOut(tween(VIEW_FADE_MS)),
        ) {
            HomeTasksList(
                tasks = ui.tasks,
                habits = ui.habits,
                planning = ui.taskPlanning,
                editingId = editingTaskId,
                leaving = ui.leavingTasks.keys,
                topInset = statusTop + 24.dp,
                // Clears the dock, and while typing the keyboard plus a field
                // that may have grown a few lines.
                bottomInset = DOCK_BOTTOM_MARGIN + DOCK_HEIGHT + if (ui.dockTyping) 64.dp else 8.dp,
                modifier = aboveKeyboard,
                onToggle = { task ->
                    coroutineScope.launch { runCatching { tasksRepo.setDone(task.id, !task.done) }.onSuccess { if (!task.done) Analytics.use(context, Analytics.Feature.TASK_DONE, Analytics.Source.HOME) } }
                },
                onHold = { task -> ui.taskSheet = HeldTask(task, TaskDay.today()) },
                later = ui.laterTasks,
                laterOpen = ui.laterOpen,
                onLaterOpenChange = { ui.laterOpen = it },
                onLaterToggle = { task, date ->
                    coroutineScope.launch { runCatching { tasksRepo.setDone(task.id, !task.done, date) }.onSuccess { if (!task.done) Analytics.use(context, Analytics.Feature.TASK_DONE, Analytics.Source.HOME) } }
                },
                onLaterHold = { task, date -> ui.taskSheet = HeldTask(task, date) },
                others = ui.otherTasks,
                onOtherToggle = { task ->
                    coroutineScope.launch { runCatching { tasksRepo.setDone(task.id, !task.done) }.onSuccess { if (!task.done) Analytics.use(context, Analytics.Feature.TASK_DONE, Analytics.Source.HOME) } }
                },
                onPullUpAtBottom = if (ui.dockTyping || editingTaskId != null) null else openSearch,
                aiAvailable = ui.taskAiAvailable,
                onFocus = {
                    deepFromTasks = true
                    deepStartSheet = true
                },
                focusNote = focusNote,
                onFocusNoteGone = { focusNote = null },
                onLeft = { task ->
                    val leave = ui.leavingTasks[task.id]
                    coroutineScope.launch {
                        when (leave) {
                            TaskLeave.DELETE -> deleteTask(context, tasksRepo, task, TaskDay.today(), coroutineScope)
                            TaskLeave.TOMORROW -> {
                                val today = TaskDay.today()
                                moveTask(context, tasksRepo, task, today, TaskDay.addDays(today, 1), coroutineScope, is24Hour)
                            }
                            null -> Unit
                        }
                        ui.leavingTasks = ui.leavingTasks - task.id
                    }
                },
                onHabitToggle = { item ->
                    coroutineScope.launch {
                        val repo = HabitsRepository(context.applicationContext)
                        runCatching {
                            if (item.display.isDoneToday) {
                                repo.unmarkToday(item.definition.id)
                            } else if (item.display.canTapToday) {
                                val state = repo.markToday(item.definition.id)
                                if (state?.isDoneToday == true) Analytics.use(context, Analytics.Feature.HABIT_DONE, Analytics.Source.HOME)
                                HabitMilestones.celebrate(context, item.definition.id, item.definition.name, item.display.isDoneToday, state)
                                if (state?.isDoneToday == true && item.definition.askHowItWent) {
                                    ui.howItWentHabit = item.definition.id to item.definition.name
                                }
                                if (state?.isDoneToday == true) {
                                    // The change tick reloads the list after a mark. Setting this row
                                    // covers the tick staying quiet because a check-in is dated ahead.
                                    ui.habits = ui.habits.map { if (it.definition.id == item.definition.id) it.copy(display = state) else it }
                                    return@runCatching
                                }
                            }
                            // The change ticks follow the newest check-in, so
                            // unmarking an older one would not be noticed.
                            ui.habits = repo.snapshotForHome()
                        }
                    }
                },
            )
        }
        AnimatedVisibility(
            visible = homeView == HomeView.NOTIFICATIONS && !dockActive,
            enter = fadeIn(tween(VIEW_FADE_MS)),
            exit = fadeOut(tween(VIEW_FADE_MS)),
        ) {
            NotificationsView(
                notified = notified,
                appList = appList,
                profile = profileState.active,
                essentials = essentials,
                notificationAccess = notificationAccess,
                prefs = prefs,
                horizontalAlignment = horizontalAlignment,
                textAlign = textAlign,
                bottomAligned = bottomAlignment,
                topInset = statusTop + 24.dp,
                dockTop = dockTop,
                onOpen = { viewModel.selectedApp(it, Constants.FLAG_LAUNCH_APP) },
                onLongPress = { app ->
                    ui.sheetTarget = AppSheetTarget(
                        app = app,
                        essentialSlot = essentials.firstOrNull {
                            it.pkg == app.appPackage && it.user == app.user.toString()
                        }?.slot,
                        fromEssentials = false,
                    )
                },
                onPullUpAtBottom = openSearch,
            )
        }

        AnimatedVisibility(
            visible = homeView == HomeView.WIDGETS && !dockActive,
            enter = fadeIn(tween(VIEW_FADE_MS)),
            exit = fadeOut(tween(VIEW_FADE_MS)),
        ) {
            WidgetsPage(
                editing = editingWidgets,
                topInset = statusTop + 24.dp,
                bottomInset = dockTop + 8.dp,
                onPullUpAtBottom = if (editingWidgets) null else openSearch,
            )
        }

        AnimatedVisibility(
            visible = homeView == HomeView.SETTINGS && !dockActive,
            enter = fadeIn(tween(VIEW_FADE_MS)),
            exit = fadeOut(tween(VIEW_FADE_MS)),
        ) {
            Box(Modifier.fillMaxSize()) {
                settings(PaddingValues(top = statusTop, bottom = dockTop + 8.dp), showTour)
                // The dock is see-through; rows scrolling under it would print through.
                // Glass lets them pass under the floating dock, as on iOS.
                if (!glass) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            // Grows with the keyboard, for a search pill riding on it.
                            .layout { measurable, constraints ->
                                val height = (dockTop + 8.dp).roundToPx() + keyboard.lift(this)
                                val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                                layout(placeable.width, height) { placeable.place(0, 0) }
                            }
                            .background(Color.Black),
                    )
                }
            }
        }

        // Essentials only: Tasks and Notifications already use this slot.
        val lineVisible = homeView == HomeView.ESSENTIALS && !dockActive && !deepModeActive && !ui.editPrompt && !editingHome && !ui.taskComposing && !imeVisible
        // Hidden, the line leaves composition and its last bounds go stale.
        SideEffect { ui.lineShown = lineVisible && hasLines }
        val openLineApp: (String) -> Unit = { pkg ->
            Analytics.use(context, Analytics.Feature.NOW_PLAYING, Analytics.Source.HOME)
            viewModel.selectedApp(AppModel(pkg, null, pkg, null, false, android.os.Process.myUserHandle()), Constants.FLAG_LAUNCH_APP)
        }
        HomeLinePager(
            lines = homeLines,
            visible = lineVisible,
            onOpenApp = openLineApp,
            onMenu = { lineMenu = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dockTop + NOW_PLAYING_DOCK_GAP)
                .onGloballyPositioned { ui.lineBounds = it.boundsInRoot() },
        )

        // At the top, clear of the dock and Now playing, so Copy is hard to miss.
        // Essentials keeps 112dp free up there. Essentials only, like Now playing.
        OtpLine(
            home = homeOtp,
            visible = homeView == HomeView.ESSENTIALS && !dockActive && !ui.editPrompt && !editingHome && !ui.taskComposing && !imeVisible,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = statusTop + 8.dp),
        )

        // Time, date and battery in the same spot. A sign-in code takes its place while it shows.
        HomeTimeLine(
            visible = timeLineOn && homeOtp == null && lineVisible,
            onOpen = { openClock(context, prefs, viewModel) },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp),
        )

        // A Settings page searching through the dock's pill.
        val dockSearch = DockSearch.field.takeIf { homeView == HomeView.SETTINGS }
        // Leaving the page while typing takes the field away with focus still in it.
        LaunchedEffect(dockSearch) {
            if (dockSearch == null && homeView != HomeView.TASKS) ui.dockTyping = false
        }
        // Hidden while docked, and while typing elsewhere (a new habit): the
        // keyboard covers it anyway and its taps would land on the text. On
        // Tasks, and on a Settings page that searches through it, the dock
        // holds the field, so it stays and rides the keyboard.
        if ((editingHome || editingWidgets) && !dockActive) {
            EditHomeDone(
                onClick = {
                    editingHome = false
                    editingWidgets = false
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navBottom + DOCK_BOTTOM_MARGIN),
            )
        } else if (!dockActive && !deepModeActive && !ui.taskComposing && (!imeVisible || homeView == HomeView.TASKS || dockSearch != null)) {
            val tasksFull = ui.tasks.size >= TasksRepository.MAX_TASKS_PER_DAY
            val dockModifier = Modifier
                .align(Alignment.BottomCenter)
                // Rides on the keyboard's edge, up and back down with it.
                .then(aboveKeyboard)
                .padding(bottom = DOCK_BOTTOM_MARGIN)
                .onGloballyPositioned { ui.dockBounds = it.boundsInRoot() }
            TaskDraftScope(taskDraftState, ui.keepAsText, dayFirst) { draft, draftLine ->
                HomeDock(
                    current = homeView,
                    expanded = ui.dockExpanded,
                    onExpandedChange = { ui.dockExpanded = it },
                    onSelect = { view ->
                        ui.editPrompt = false
                        if (view != homeView) context.hapticTick()
                        homeView = view
                    },
                    onSearch = { onNavigateToAppDrawer(Constants.FLAG_LAUNCH_APP, false) },
                    // Capture (N55): hold Search for one sentence, filed without a chat.
                    onSearchLongPress = if (!com.vkpdeveloper.ftw.ai.AiGate.isOn(context)) null else {
                        {
                            context.hapticTick()
                            Analytics.use(context, Analytics.Feature.CAPTURE, Analytics.Source.HOME)
                            context.startActivity(com.vkpdeveloper.ftw.ai.capture.CaptureActivity.intent(context))
                        }
                    },
                    views = dockViews,
                    // Profiles: the switcher sheet, or with only one, Settings > Profiles to make another.
                    onLongPress = {
                        context.hapticTick()
                        ui.dockExpanded = false
                        if (profileState.multiple) {
                            ui.profileSheet = true
                        } else {
                            viewModel.openSettingsPane.value = com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane.PROFILES
                        }
                    },
                    field = if (homeView == HomeView.TASKS) DockField(
                        draft = draft,
                        placeholder = if (tasksFull) {
                            androidx.compose.ui.res.stringResource(R.string.tasks_full, TasksRepository.MAX_TASKS_PER_DAY)
                        } else {
                            androidx.compose.ui.res.stringResource(R.string.tasks_add_hint)
                        },
                        icon = if (editingTaskId != null) R.drawable.ic_hi_rename else R.drawable.ic_hi_plus,
                        enabled = editingTaskId != null || (!tasksFull && !ui.taskPlanning),
                        typing = ui.dockTyping,
                        editing = editingTaskId != null,
                        onDraftChange = {
                            taskDraft = it
                            if (it.isBlank()) ui.keepAsText = false
                        },
                        highlights = draftLine?.spans.orEmpty(),
                        whenLabel = if (ui.dockTyping) draftLine?.let { TaskWhen.label(it.date!!, it.time, is24Hour) } else null,
                        onKeepAsText = { ui.keepAsText = true },
                        onTypingChange = { typing ->
                            ui.dockTyping = typing
                            if (typing) ui.dockExpanded = false
                            // Back or a tap outside drops focus: that cancels an edit.
                            else endTaskEdit()
                        },
                        onSubmit = {
                            val text = taskDraft.trim()
                            val line = draftLine
                            val readDays = !ui.keepAsText
                            ui.keepAsText = false
                            val editing = editingTaskId
                            if (editing != null) {
                                val from = editingDate
                                endTaskEdit()
                                if (text.isNotEmpty()) {
                                    coroutineScope.launch { saveTaskEdit(context, tasksRepo, editing, from, text, line, is24Hour) }
                                }
                                focusManager.clearFocus()
                            } else if (text.isEmpty()) {
                                // An empty Done is how you say you're finished adding.
                                focusManager.clearFocus()
                            } else {
                                taskDraft = ""
                                coroutineScope.launch { addTypedTask(text, line, readDays) }
                            }
                        },
                    ) else dockSearch?.let { search ->
                        DockField(
                            draft = search.query.value,
                            placeholder = search.hint,
                            icon = R.drawable.ic_hi_search,
                            enabled = true,
                            typing = ui.dockTyping,
                            editing = false,
                            onDraftChange = { search.query.value = it },
                            onTypingChange = { typing ->
                                ui.dockTyping = typing
                                if (typing) ui.dockExpanded = false
                            },
                            onSubmit = { focusManager.clearFocus() },
                            search = true,
                        )
                    },
                    modifier = dockModifier,
                )
            }
        }

        AnimatedVisibility(
            visible = ui.editPrompt && !editingHome && !editingWidgets &&
                (homeView == HomeView.ESSENTIALS || homeView == HomeView.WIDGETS) && !dockActive,
            enter = fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 3 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dockTop + 10.dp),
        ) {
            EditHomePrompt(
                text = if (homeView == HomeView.WIDGETS) "Edit widgets" else "Edit Home",
                onClick = {
                    ui.editPrompt = false
                    if (homeView == HomeView.WIDGETS) editingWidgets = true else editingHome = true
                },
            )
        }

        // The new profile's name, in the middle of the screen for a moment.
        ProfileOverlays(
            sheetOpen = ui.profileSheet,
            onSheetOpenChange = { ui.profileSheet = it },
            modifier = Modifier.align(Alignment.Center),
        )

        // Set default launcher, held back until Settings has been opened once.
        val showFirstRun = prefs.firstSettingsOpen
        val showSetDefault = !showFirstRun && tourStep == null && (isDefault == false) && !prefs.hideSetDefaultLauncher

        if (dockActive || deepModeActive || homeView != HomeView.ESSENTIALS || ui.editPrompt || editingHome) {
            // nothing else on the home surface while docked, in the lists or editing
        } else if (showSetDefault) {
            MakeHomeCapsule(
                onClick = { viewModel.resetLauncherLiveData.call() },
                onClose = {
                    prefs.hideSetDefaultLauncher = true
                    context.showToast("You can do this later in Settings > Permissions")
                    viewModel.refreshHome(false)
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 20.dp).padding(bottom = dockTop + 40.dp)
                    .padBottom { nowPlayingRoom.value },
            )
        }

        // Dock mode overlay — transparent so the wallpaper shows through; the
        // home content underneath fades out via homeContentAlpha. Dimmed and
        // stacked (time + date/battery) so it reads as an ambient nightstand
        // clock. Stays composed through the fade (dockAlpha > 0f); only blocks
        // gestures once fully docked so a fading-out dock can't eat home taps.
        if (dockFaceShown) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (dockActive) Modifier.bedsideClockTouches { ui.dockHideOffered = true } else Modifier
                    )
                    .fadeAlpha { dockAlpha.value * DOCK_FACE_ALPHA },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier.rotate(dockClockRotation),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CountUpClock(
                        time = ui.timeText,
                        style = FtwTheme.typography.timeText.copy(fontSize = DOCK_CLOCK_FONT_SIZE),
                    )
                    FtwText(
                        text = ui.dockSubtitle,
                        glow = true,
                        style = FtwTheme.typography.dateText,
                        alpha = DOCK_SUBTITLE_ALPHA,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    // Turns the right way up with the clock, so it reads beside it.
                    BedsideHideCapsule(
                        visible = ui.dockHideOffered && dockActive,
                        onHide = {
                            ui.dockHideOffered = false
                            ui.dockSessionDisabled = true
                        },
                        onTimeout = { ui.dockHideOffered = false },
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
        }

        // Session-disable dot: a small circular tap target at the top of the
        // dock face. Tapping it opts out of dock mode for this charging
        // session only (until the charger is unplugged and replugged). Only
        // tappable while fully docked.
        if (dockActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { ui.dockSessionDisabled = true }
                    .semantics { contentDescription = "Hide clock until unplugged" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.35f)),
                )
            }
        }

        // Over the dock too, so a touch anywhere closes it and goes nowhere.
        BackHandler(enabled = lineMenu != null) { lineMenu = null }
        CapabilityEnabler(prefs) { enable ->
            val menuLine = lineMenu?.takeIf { lineVisible }
            HomeLineMenu(
                actions = menuLine?.let { lineActions(context, prefs, it, openLineApp, enable) },
                bottom = dockTop + NOW_PLAYING_DOCK_GAP + NOW_PLAYING_HEIGHT + 4.dp,
                onDismiss = { lineMenu = null },
            )
        }

        // The day's tip: one quiet line above the dock, never over home. The
        // next tap or swipe anywhere puts it away (see onNextGesture above).
        val tipVisible = ui.tipShown && lineVisible && !showSetDefault && tourStep == null
        SideEffect { ui.tipLineShown = tipVisible }
        HomeTipLine(
            tip = LauncherTips.SHOWN.getOrNull(ui.tipCursor).takeIf { ui.tipShown },
            visible = tipVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dockTop + 40.dp)
                .padBottom { nowPlayingRoom.value },
        )

        tourStep?.let { step ->
            val emptyHome = essentials.isEmpty() && homeContent == Constants.HomeContent.APPS
            HomeTour(
                step = step,
                dockBounds = ui.dockBounds,
                nameBounds = ui.firstNameBounds,
                findAppsBounds = ui.findAppsBounds.takeIf { emptyHome },
                views = dockViews,
                onFindApps = {
                    endTour()
                    ui.pickingApps = true
                },
                onNext = { goToTourStep(TourStep.after(step, isFtwDefault(context), emptyHome)) },
                onSkip = { goToTourStep(TourStep.afterSkip(step, prefs.usageQuestionAsked)) },
                onShareUsage = { share ->
                    // Analytics watches this pref: off stops sending at once.
                    prefs.shareUsage = share
                    prefs.usageQuestionAsked = true
                    goToTourStep(TourStep.after(step, isFtwDefault(context), emptyHome))
                },
                onSetDefault = {
                    // Move on first so the tour picks up at search when the
                    // system dialog closes.
                    goToTourStep(TourStep.SEARCH)
                    PermissionFlowGuard.begin()
                    viewModel.resetLauncherLiveData.call()
                },
            )
        }

        if (ui.pickingApps) {
            val onHome = remember(essentials) { essentials.map { it.pkg to it.user }.toSet() }
            val apps = remember(appList, onHome) {
                appList.orEmpty().filter { (it.appPackage to it.user.toString()) !in onHome }
            }
            PickApps(
                apps = apps,
                room = Essentials.MAX - essentials.size,
                onAdd = { picked ->
                    picked.forEach { Essentials.add(prefs, it) }
                    viewModel.refreshHome(false)
                    ui.pickingApps = false
                },
                onClose = { ui.pickingApps = false },
            )
        }

        // Long-press sheet for any app on the home surface. Last in the Box
        // so it draws over the dock and everything else.
        // AnimatedContent keeps the outgoing target composed through its exit;
        // the sheet animates its own scrim and panel. No size transform: the
        // default one grows the container from the empty state, clipping the
        // sheet so it seemed to open out of a corner.
        AnimatedContent(
            targetState = ui.sheetTarget,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "appSheet",
        ) { target ->
            target?.let { current ->
                AppSheet(
                    target = current,
                    onDismiss = { ui.sheetTarget = null },
                    onToggleEssential = {
                        val slot = current.essentialSlot
                        val label = current.app.appLabel
                        if (slot != null) {
                            Essentials.remove(prefs, slot)
                            context.showToast("$label removed from Home")
                        } else if (Essentials.add(prefs, current.app)) {
                            context.showToast("$label added to Home")
                        } else {
                            context.showToast(context.getString(R.string.home_full, Essentials.MAX))
                        }
                        viewModel.refreshHome(false)
                        ui.sheetTarget = null
                    },
                    onRename = { label ->
                        val slot = current.essentialSlot
                        if (current.fromEssentials && slot != null) {
                            Essentials.rename(prefs, slot, label)
                        } else {
                            prefs.setAppRenameLabel(current.app.appPackage, label)
                            AppIndex.invalidateDerived()
                            viewModel.getAppList()
                        }
                        viewModel.refreshHome(false)
                        ui.sheetTarget = null
                    },
                    onInfo = {
                        openAppInfo(context, current.app.user, current.app.appPackage)
                        ui.sheetTarget = null
                    },
                    onSetAliases = { aliases ->
                        AppAliasController.setAliases(context, prefs, current.app.appPackage, aliases)
                        viewModel.getAppList()
                        ui.sheetTarget = null
                    },
                    onUninstall = {
                        if (context.isSystemApp(current.app.appPackage)) {
                            context.showToast(context.getString(R.string.system_app_cannot_delete))
                        } else {
                            context.uninstall(current.app.appPackage)
                        }
                        ui.sheetTarget = null
                    },
                    onClearNotifications = if (homeView != HomeView.NOTIFICATIONS || current.app.appPackage !in notified.value) null else {
                        {
                            if (!NotifiedApps.clear(current.app.appPackage)) context.showToast("Couldn't clear them")
                            ui.sheetTarget = null
                        }
                    },
                )
            }
        }

        AnimatedContent(
            targetState = ui.linkSheet,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "ui.linkSheet",
        ) { target ->
            target?.let { link ->
                LinkSheet(link = link, onDismiss = { ui.linkSheet = null }, onHomeChanged = { viewModel.refreshHome(false) })
            }
        }

        AnimatedContent(
            targetState = ui.shortcutSheet,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "ui.shortcutSheet",
        ) { target ->
            target?.let { shortcut ->
                ShortcutSheet(shortcut = shortcut, onDismiss = { ui.shortcutSheet = null }, onHomeChanged = { viewModel.refreshHome(false) })
            }
        }

        AnimatedContent(
            targetState = ui.taskSheet,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "ui.taskSheet",
        ) { target ->
            target?.let { held ->
                val task = held.task
                val onToday = held.date == TaskDay.today()
                TaskSheet(
                    task = task,
                    moveLabel = if (onToday) "Move to tomorrow" else "Move to today",
                    onDismiss = { ui.taskSheet = null },
                    onEdit = {
                        ui.taskSheet = null
                        if (editingTaskId == null) draftBeforeEdit = taskDraft
                        taskDraft = task.text
                        editingTaskId = task.id
                        editingDate = held.date
                    },
                    onMove = {
                        ui.taskSheet = null
                        // Later rows have no leaving motion; the fold just updates.
                        if (!onToday) {
                            coroutineScope.launch {
                                moveTask(context, tasksRepo, task, held.date, TaskDay.today(), coroutineScope, is24Hour)
                            }
                            return@TaskSheet
                        }
                        coroutineScope.launch {
                            val tomorrow = TaskDay.addDays(TaskDay.today(), 1)
                            val full = runCatching {
                                tasksRepo.tasksOn(tomorrow).size >= TasksRepository.MAX_TASKS_PER_DAY
                            }.getOrDefault(false)
                            if (full) {
                                val max = TasksRepository.MAX_TASKS_PER_DAY
                                context.showToast(context.resources.getQuantityString(R.plurals.tasks_day_full, max, TaskWhen.day(tomorrow), max))
                            } else {
                                ui.leavingTasks = ui.leavingTasks + (task.id to TaskLeave.TOMORROW)
                            }
                        }
                    },
                    onDelete = {
                        ui.taskSheet = null
                        if (onToday) {
                            ui.leavingTasks = ui.leavingTasks + (task.id to TaskLeave.DELETE)
                        } else {
                            coroutineScope.launch { deleteTask(context, tasksRepo, task, held.date, coroutineScope) }
                        }
                    },
                )
            }
        }
    }
}

/**
 * Reads the typed task, and the day and time in it, in a scope of its own, so
 * each keystroke recomposes the dock and not all of home.
 */
@Composable
private fun TaskDraftScope(
    draft: State<String>,
    keepAsText: Boolean,
    dayFirst: Boolean,
    content: @Composable (draft: String, line: TaskLine?) -> Unit,
) {
    val text = draft.value
    val line = remember(text, keepAsText, dayFirst) {
        if (keepAsText) null else TaskLineParser.parse(text, dayFirst = dayFirst).takeIf { it.hasWhen }
    }
    content(text, line)
}

/** [NotificationDot] while [pkg] has a notification waiting. Recomposes only when that changes. */
@Composable
private fun NotifiedDot(pkg: String, notified: State<Map<String, Long>>, modifier: Modifier) {
    val waiting by remember(pkg, notified) { derivedStateOf { pkg in notified.value } }
    if (waiting) NotificationDot(modifier)
}

@Composable
private fun NotificationsView(
    notified: State<Map<String, Long>>,
    appList: List<AppModel>?,
    profile: Profile,
    essentials: List<EssentialApp>,
    notificationAccess: Boolean,
    prefs: Prefs,
    horizontalAlignment: Alignment.Horizontal,
    textAlign: TextAlign,
    bottomAligned: Boolean,
    topInset: Dp,
    dockTop: Dp,
    onOpen: (AppModel) -> Unit,
    onLongPress: (AppModel) -> Unit,
    onPullUpAtBottom: () -> Unit,
) {
    val context = LocalContext.current
    val notifiedApps = remember(notified.value, appList, profile, essentials) {
        val byPackage = appList.orEmpty().groupBy { it.appPackage }
        notified.value.entries
            .sortedByDescending { it.value }
            .mapNotNull { byPackage[it.key]?.firstOrNull() }
            // A profile can list only its Essentials' notifications.
            .filter { app ->
                profile.notifications == Profile.NOTIFICATIONS_ALL || essentials.any { it.pkg == app.appPackage }
            }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        val waitingSpends = waitingSpendCount()
        val notifiedCounts by NotifiedApps.counts.collectAsStateWithLifecycle()
        val notifiedNow = rememberMinuteNow()
        when {
            !notificationAccess -> CapabilityEnabler(prefs) { enable ->
                HomeEmptyState(
                    icon = R.drawable.ic_hi_notifications_off,
                    title = "Notification access is off",
                    action = "Turn on",
                    onAction = {
                        enable(
                            PermissionStatus.Capability.NOTIFICATION_LISTENER,
                            "To show your notifications here, CalmOS needs to see them arrive.",
                        )
                    },
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            notifiedApps.isEmpty() -> if (waitingSpends == 0) HomeEmptyState(
                icon = R.drawable.ic_hi_notifications_off,
                title = "No notifications waiting",
                modifier = Modifier.align(Alignment.Center),
            )
            else -> AppNameList(
                apps = notifiedApps,
                horizontalAlignment = horizontalAlignment,
                textAlign = textAlign,
                bottomAligned = bottomAligned,
                topInset = topInset,
                bottomInset = dockTop + 8.dp + if (waitingSpends > 0) 62.dp else 0.dp,
                onOpen = onOpen,
                onLongPress = onLongPress,
                onPullDownAtTop = { expandNotificationDrawer(context) },
                onPullUpAtBottom = onPullUpAtBottom,
                detail = { app -> NotificationDetail.label(notifiedCounts[app.appPackage], notified.value[app.appPackage], notifiedNow) },
            )
        }
        WaitingSpendsRow(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dockTop + 10.dp, start = 20.dp, end = 20.dp),
        )
    }
}

/** [Modifier.alpha], with [alpha] read while drawing, so a running fade never recomposes. */
private fun Modifier.fadeAlpha(alpha: () -> Float) = graphicsLayer {
    val value = alpha()
    this.alpha = value
    // Modifier.alpha clips while faded.
    clip = value != 1f
}

/** Extra bottom padding read at layout, so animating it never recomposes. */
private fun Modifier.padBottom(extra: () -> Dp) = layout { measurable, constraints ->
    val bottom = extra().roundToPx()
    val placeable = measurable.measure(constraints.offset(vertical = -bottom))
    layout(placeable.width, constraints.constrainHeight(placeable.height + bottom)) {
        placeable.place(0, 0)
    }
}

/** Why a task is leaving today's list. */
/**
 * HomeScreen's plain UI state, held in one object rather than as dozens of locals.
 * A debug build keeps every local of a function alive, and past 256 registers D8 emits
 * moves that ART's verifier rejects (VerifyError in HomeScreenKt on launch).
 */
@Stable
private class HomeUiState(prefs: Prefs) {
    var todaySpend by mutableStateOf(0.0)
    var todaySteps by mutableStateOf<Long?>(null)
    var habits by mutableStateOf<List<HabitOnHome>>(emptyList())
    var recentHabits by mutableStateOf<List<HabitHomeHistory>>(emptyList())
    var tasks by mutableStateOf<List<TaskItem>>(emptyList())
    var laterTasks by mutableStateOf<List<Pair<String, List<TaskItem>>>>(emptyList())
    var otherTasks by mutableStateOf<List<Pair<String, List<TaskItem>>>>(emptyList())
    // Filled in when home starts, and only when something shows them.
    var dateText by mutableStateOf("")
    var timeText by mutableStateOf("")
    var dockSubtitle by mutableStateOf("")
    var glanceParts by mutableStateOf<List<GlancePart>>(emptyList())
    var dockCharging by mutableStateOf(false)
    var dockLandscape by mutableStateOf(false)
    var dockClockwise by mutableStateOf(true)
    // Session-only opt-out: tapping the dot disables dock mode until the
    // charger is unplugged and replugged (charging flips false → true).
    var dockSessionDisabled by mutableStateOf(false)
    // Glance bar drag offset (persisted across sessions)
    var glanceOffsetX by mutableFloatStateOf(prefs.glanceBarOffsetX)
    var glanceOffsetY by mutableFloatStateOf(prefs.glanceBarOffsetY)
    // The day's tip. `tipShown` says one is waiting; `tipCursor` is its index
    // inside [LauncherTips.SHOWN]. `tipLineShown` is whether its line is on
    // screen now, so the next touch knows to put it away.
    var tipShown by mutableStateOf(false)
    var tipCursor by mutableStateOf(0)
    var tipLineShown by mutableStateOf(false)
    // A long-press on the bedside clock offers "Hide until unplugged".
    var dockHideOffered by mutableStateOf(false)
    // "How did it go?" prompt shown right after marking a habit done when the
    // habit opted in. Holds the habit's (id, name) or null when hidden.
    var howItWentHabit by mutableStateOf<Pair<String, String>?>(null)
    var dockExpanded by mutableStateOf(false)
    var sheetTarget by mutableStateOf<AppSheetTarget?>(null)
    var linkSheet by mutableStateOf<SavedLink?>(null)
    var shortcutSheet by mutableStateOf<PinnedShortcut?>(null)
    // A long-press on empty home space offers "Edit home page"; tapping it
    // turns on editing, where names can be dragged into a new order.
    var editPrompt by mutableStateOf(false)
    // The dock's field (a new task, or a Settings page's search) has focus.
    var dockTyping by mutableStateOf(false)
    // A held task's sheet.
    var taskSheet by mutableStateOf<HeldTask?>(null)
    // "Keep as text" on the label: this draft's day words stay plain words.
    var keepAsText by mutableStateOf(false)
    var laterOpen by mutableStateOf(false)
    // Tasks shrinking out of the list after Delete or Move to tomorrow; the
    // write happens once the row is gone.
    var leavingTasks by mutableStateOf(emptyMap<String, TaskLeave>())
    var dockBounds by mutableStateOf<Rect?>(null)
    var lineBounds by mutableStateOf<Rect?>(null)
    var lineShown by mutableStateOf(false)
    var firstNameBounds by mutableStateOf<Rect?>(null)
    var findAppsBounds by mutableStateOf<Rect?>(null)
    // Find apps, and Add app while editing: tick names, then add them all at once.
    var pickingApps by mutableStateOf(false)
    var profileSheet by mutableStateOf(false)
    var habitsRegistryTick by mutableIntStateOf(0)
    // The day the lists were last read for; a resume on a new day re-reads them.
    var tasksDay by mutableStateOf("")
    var taskAiAvailable by mutableStateOf(false)
    var taskPlanning by mutableStateOf(false)
    // Owned here, not in the composer, because the root gesture handler below
    // has to know when a field is focused.
    var taskComposing by mutableStateOf(false)
}

private enum class TaskLeave { DELETE, TOMORROW }

/** A held task and the day it lives on. */
private data class HeldTask(val task: TaskItem, val date: String)

private suspend fun deleteTask(context: Context, repo: TasksRepository, task: TaskItem, date: String, scope: CoroutineScope) {
    if (!runCatching { repo.delete(task.id, date) }.getOrDefault(false)) return
    FtwToast.show(context, ToastMessage("Task deleted", action = "Undo", onAction = {
        scope.launch { restoreTask(context, repo, task, date) }
    }))
}

/** Adds the task to [to], then takes it off [from]. Undo reverses both. */
private suspend fun moveTask(
    context: Context,
    repo: TasksRepository,
    task: TaskItem,
    from: String,
    to: String,
    scope: CoroutineScope,
    is24Hour: Boolean,
) {
    val moved = runCatching { repo.add(task.text, to, task.time) }.getOrNull()
    if (moved == null) {
        context.showToast("${TaskWhen.day(to)} already has ${TasksRepository.MAX_TASKS_PER_DAY} tasks")
        return
    }
    runCatching { repo.delete(task.id, from) }
    FtwToast.show(context, ToastMessage("Moved to ${whereLabel(to, null, is24Hour)}", action = "Undo", onAction = {
        scope.launch {
            runCatching { repo.delete(moved.id, to) }
            restoreTask(context, repo, task, from)
        }
    }))
}

private suspend fun restoreTask(context: Context, repo: TasksRepository, task: TaskItem, date: String) {
    if (!runCatching { repo.restore(task, date) }.getOrDefault(false)) {
        context.showToast("${TaskWhen.day(date)} already has ${TasksRepository.MAX_TASKS_PER_DAY} tasks")
    }
}

/**
 * Saves an edited task. A day typed into the edit moves the task there,
 * keeping its time unless a new one was typed.
 */
private suspend fun saveTaskEdit(
    context: Context,
    repo: TasksRepository,
    id: String,
    from: String,
    text: String,
    line: TaskLine?,
    is24Hour: Boolean,
) {
    val to = line?.date
    if (line == null || to == null || to == from) {
        runCatching { repo.rename(id, line?.text ?: text, from, line?.time) }
        return
    }
    val task = runCatching { repo.tasksOn(from) }.getOrDefault(emptyList()).firstOrNull { it.id == id } ?: return
    val moved = runCatching { repo.add(line.text, to, line.time ?: task.time) }.getOrNull()
    if (moved == null) {
        context.showToast("${TaskWhen.day(to)} already has ${TasksRepository.MAX_TASKS_PER_DAY} tasks")
        return
    }
    runCatching { repo.delete(id, from) }
    FtwToast.show(context, ToastMessage("Moved to ${whereLabel(to, moved.time, is24Hour)}"))
}

/** "tomorrow, 9 pm" or "Sun 8 Nov", to sit inside a sentence. */
private fun whereLabel(date: String, time: String?, is24Hour: Boolean): String {
    val today = TaskDay.today()
    val day = TaskWhen.day(date, today).let { if (TaskDay.daysBetween(today, date) in 0..1) it.lowercase() else it }
    return listOfNotNull(day, time?.let { TaskWhen.time(it, is24Hour) }).joinToString(", ")
}

@Composable
private fun HabitChip(item: HabitOnHome, onTap: () -> Unit, onLongPress: () -> Unit) {
    val alpha = when {
        item.display.isDoneToday -> HABIT_ALPHA_DONE
        item.display.canTapToday -> HABIT_ALPHA_DUE
        else -> HABIT_ALPHA_PENDING
    }
    val mark = if (item.display.isDoneToday) "✓ " else ""
    FtwText(
        text = mark + habitLabel(item.definition.name, item.display),
        glow = true,
        style = FtwTheme.typography.textSmall,
        alpha = alpha,
        maxLines = 1,
        modifier = Modifier.ftwGestures(FtwGestures(onClick = onTap, onLongClick = onLongPress, labels = HABIT_LABELS))
    )
}

private val HABIT_LABELS = GestureLabels(click = "Mark done", longClick = "Mark not done")

private val HOME_GESTURE_LABELS = GestureLabels(
    longClick = "Edit home",
    doubleClick = "Lock phone",
    swipeUp = "Open search",
    swipeDown = "Show notifications",
    swipeLeft = "Next profile",
    swipeRight = "Previous profile",
)

/** Name + done/elapsed tally; a habit with no scheduled days behind it yet shows no "0/0". */
private fun habitLabel(name: String, display: HabitDisplayState): String =
    if (display.elapsedDays > 0) "$name ${display.doneDays}/${display.elapsedDays}" else name

/** How long this week's focus total waits for the Tasks view after a session. */
private const val FOCUS_NOTE_KEPT_MS = 30 * 60_000L

private const val HABIT_ALPHA_DONE = 0.9f
// Due today but not marked: readable on any wallpaper. Not due today: quieter.
private const val HABIT_ALPHA_DUE = 0.7f
private const val HABIT_ALPHA_PENDING = 0.4f

// Dot history sizing + alphas for the home "habits" mode. Dots are drawn as
// real circles (not font glyphs ●/○, whose filled vs hollow forms render at
// different optical sizes) so every dot is exactly the same diameter.
private val DOT_SIZE = 12.dp
private val DOT_BORDER = 1.5.dp
private const val DOT_FILLED = true
private const val DOT_HOLLOW = false
private const val DOT_ALPHA_DONE = 0.9f
private const val DOT_ALPHA_MISSED = 0.3f
private const val DOT_ALPHA_PENDING = 0.5f
private const val DOT_ALPHA_OFF = 0.2f

/**
 * One habit row in the home "habits history" mode: the name + done/elapsed
 * tally, then a row of dots for this week (Monday→today). Filled dot = done,
 * hollow = missed, hollow-faint = today not yet marked, filled-faint = a
 * non-scheduled (off) day.
 * Tap marks today done; long-press un-marks.
 */
@Composable
private fun HabitHistoryRow(
    item: HabitHomeHistory,
    horizontalAlignment: Alignment.Horizontal,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .ftwGestures(FtwGestures(onClick = onTap, onLongClick = onLongPress, labels = HABIT_LABELS)),
        horizontalAlignment = horizontalAlignment,
    ) {
        FtwText(
            text = habitLabel(item.definition.name, item.display),
            glow = true,
            style = FtwTheme.typography.textMedium,
            alpha = if (item.display.isDoneToday) HABIT_ALPHA_DONE else HABIT_ALPHA_PENDING,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            item.recent.forEachIndexed { index, mark ->
                if (index > 0) Spacer(modifier = Modifier.width(6.dp))
                val (filled, dotAlpha) = when (mark) {
                    HabitDayMark.DONE -> DOT_FILLED to DOT_ALPHA_DONE
                    HabitDayMark.MISSED -> DOT_HOLLOW to DOT_ALPHA_MISSED
                    HabitDayMark.TODAY_PENDING -> DOT_HOLLOW to DOT_ALPHA_PENDING
                    HabitDayMark.OFF -> DOT_FILLED to DOT_ALPHA_OFF
                }
                HabitDot(filled = filled, alpha = dotAlpha)
            }
        }
    }
}

/**
 * A single habit-history dot, drawn as a real circle so filled and hollow dots
 * are always the same diameter. Filled = solid disc; hollow = ring outline.
 */
@Composable
private fun HabitDot(filled: Boolean, alpha: Float) {
    val color = FtwTheme.colors.primary.copy(alpha = alpha)
    val shape = androidx.compose.foundation.shape.CircleShape
    Box(
        modifier = Modifier
            .size(DOT_SIZE)
            .clip(shape)
            .then(
                if (filled) {
                    Modifier.background(color)
                } else {
                    Modifier.border(DOT_BORDER, color, shape)
                }
            )
    )
}

/** Hours [start, end) considered "day time" in the device's local timezone. */
private const val TIP_DAY_START_HOUR = 6
private const val TIP_DAY_END_HOUR = 20

/**
 * True when the daily launcher tip should be surfaced right now: the user
 * hasn't muted tips, the local time is between [TIP_DAY_START_HOUR] and
 * [TIP_DAY_END_HOUR], and we haven't already shown one today.
 */
private fun shouldShowTipNow(prefs: com.vkpdeveloper.ftw.data.Prefs): Boolean {
    if (!prefs.tipsEnabled) return false
    val cal = Calendar.getInstance()
    val hour = cal.get(Calendar.HOUR_OF_DAY)
    if (hour !in TIP_DAY_START_HOUR until TIP_DAY_END_HOUR) return false
    val year = cal.get(Calendar.YEAR)
    val day = cal.get(Calendar.DAY_OF_YEAR)
    return prefs.tipLastShownYear != year || prefs.tipLastShownDayOfYear != day
}

/** Puts the day's tip away and moves the catalogue on, so tomorrow brings the next one. */
private fun dismissTip(prefs: Prefs, ui: HomeUiState) {
    val total = LauncherTips.SHOWN.size
    if (total > 0) prefs.tipIndex = (ui.tipCursor.coerceIn(0, total - 1) + 1) % total
    ui.tipShown = false
    ui.tipLineShown = false
}

/** Stamp "shown" with today's local date so we don't surface again until tomorrow. */
private fun markTipShownToday(prefs: com.vkpdeveloper.ftw.data.Prefs) {
    val cal = Calendar.getInstance()
    prefs.tipLastShownYear = cal.get(Calendar.YEAR)
    prefs.tipLastShownDayOfYear = cal.get(Calendar.DAY_OF_YEAR)
}

private fun buildTimeText(context: Context): String {
    val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
}

private val DOCK_CLOCK_FONT_SIZE = 120.sp
/** The docked face sits dimmed so it reads as an ambient nightstand clock. */
private const val DOCK_FACE_ALPHA = 0.7f
private const val DOCK_SUBTITLE_ALPHA = 0.55f
private const val DOCK_FADE_MS = 600
private const val VIEW_FADE_MS = 220

/** Plain black home with nothing but Essentials, Notifications and Tasks. */
private const val MINIMAL_HOME = true

/** Shortest time between two resume checks for config.json and habit.json edited outside ftw. */
private const val EXTERNAL_PULL_GAP_MS = 60_000L

/** Process-wide, so home rebuilt on the way back from the drawer doesn't check again. Main thread only. */
private var lastExternalPullAt = Long.MIN_VALUE / 2


/** The latest battery broadcast, read without listening; null if the system has none. */
private fun stickyBattery(context: Context): Intent? =
    runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()

/** On a charger by the plug, not the battery status: see [BedsideClockRules.onCharger]. */
private fun isOnCharger(battery: Intent?): Boolean =
    battery != null && BedsideClockRules.onCharger(battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0))

/**
 * Home-screen clock that animates each changed character with an upward
 * "count-up" roll: the outgoing glyph slides up and out while the incoming
 * one rises into place. Only characters that actually change animate, so a
 * minute tick rolls just the minute digits, not the whole string.
 */
@Composable
private fun CountUpClock(
    time: String,
    modifier: Modifier = Modifier,
    style: TextStyle = FtwTheme.typography.timeText,
) {
    val glass = isGlass
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        time.forEachIndexed { index, ch ->
            AnimatedContent(
                targetState = ch,
                transitionSpec = {
                    (slideInVertically { h -> h } + fadeIn()) togetherWith
                        (slideOutVertically { h -> -h } + fadeOut()) using
                        SizeTransform(clip = false)
                },
                label = "clock_char_$index",
            ) { c ->
                if (glass) {
                    // FtwText drops a style's shadow, so Glass draws its own soft lift.
                    androidx.compose.material3.Text(
                        text = c.toString(),
                        style = style.copy(color = FtwTheme.colors.primary, shadow = GLASS_LIFT),
                        modifier = Modifier.clipToBounds(),
                    )
                } else {
                    FtwText(
                        text = c.toString(),
                        glow = true,
                        style = style,
                        modifier = Modifier.clipToBounds(),
                    )
                }
            }
        }
    }
}

private fun buildDateText(context: Context, prefs: Prefs): String {
    val dateFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
    var dateText = dateFormat.format(Date())
    // The glance bar already shows battery when that item is on; don't say it twice.
    if (!prefs.showStatusBar && !prefs.glanceShowBattery) {
        val battery = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (battery > 0) {
            dateText = context.getString(R.string.day_battery, dateText, battery)
        }
    }
    return dateText.replace(".,", ",")
}

/**
 * Builds the dock face subtitle: date + battery %. Always appends battery
 * (the dock only shows while charging, so charge level is the useful glance),
 * independent of the status-bar pref that gates [buildDateText]. The level
 * comes from the battery broadcast, the same number the status bar shows.
 */
private fun buildDockSubtitle(context: Context, batteryIntent: Intent?): String {
    val date = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(Date())
    val battery = batteryIntent?.let {
        HomeTimeLineText.percent(
            level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
        )
    } ?: (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    val subtitle = if (battery in 1..100) {
        context.getString(R.string.day_battery, date, battery)
    } else {
        date
    }
    return subtitle.replace(".,", ",")
}

private fun openClock(ctx: Context, prefs: Prefs, viewModel: MainViewModel) {
    if (prefs.clockAppPackage.isBlank()) {
        openAlarmApp(ctx)
    } else {
        viewModel.selectedApp(
            AppModel(
                "Clock",
                null,
                prefs.clockAppPackage,
                prefs.clockAppClassName,
                false,
                getUserHandleFromString(ctx, prefs.clockAppUser),
            ),
            Constants.FLAG_LAUNCH_APP,
        )
    }
}

private fun openCalendarApp(ctx: Context, prefs: Prefs, viewModel: MainViewModel) {
    if (prefs.calendarAppPackage.isBlank()) {
        openCalendar(ctx)
    } else {
        viewModel.selectedApp(
            AppModel(
                "Calendar",
                null,
                prefs.calendarAppPackage,
                prefs.calendarAppClassName,
                false,
                getUserHandleFromString(ctx, prefs.calendarAppUser),
            ),
            Constants.FLAG_LAUNCH_APP,
        )
    }
}

private fun homeAppClicked(ctx: Context, viewModel: MainViewModel, prefs: Prefs, location: Int) {
    val name = prefs.getAppName(location)
    if (name.isEmpty()) {
        ctx.showToast(ctx.getString(R.string.long_press_to_select_app))
        return
    }
    viewModel.selectedApp(
        AppModel(
            name,
            null,
            prefs.getAppPackage(location),
            prefs.getAppActivityClassName(location),
            false,
            getUserHandleFromString(ctx, prefs.getAppUser(location)),
        ),
        Constants.FLAG_LAUNCH_APP,
    )
}

private fun flagForHomeApp(location: Int): Int = when (location) {
    1 -> Constants.FLAG_SET_HOME_APP_1
    2 -> Constants.FLAG_SET_HOME_APP_2
    3 -> Constants.FLAG_SET_HOME_APP_3
    4 -> Constants.FLAG_SET_HOME_APP_4
    5 -> Constants.FLAG_SET_HOME_APP_5
    6 -> Constants.FLAG_SET_HOME_APP_6
    7 -> Constants.FLAG_SET_HOME_APP_7
    8 -> Constants.FLAG_SET_HOME_APP_8
    else -> Constants.FLAG_SET_HOME_APP_1
}

private fun openScreenTimeDigitalWellbeing(ctx: Context) {    val intent = Intent()
    try {
        intent.setClassName(
            Constants.DIGITAL_WELLBEING_PACKAGE_NAME,
            Constants.DIGITAL_WELLBEING_ACTIVITY,
        )
        ctx.startActivity(intent)
    } catch (_: Exception) {
        try {
            intent.setClassName(
                Constants.DIGITAL_WELLBEING_SAMSUNG_PACKAGE_NAME,
                Constants.DIGITAL_WELLBEING_SAMSUNG_ACTIVITY,
            )
            ctx.startActivity(intent)
        } catch (_: Exception) {
        }
    }
}

private fun showStatusBar(ctx: Context) {
    val activity = (ctx as? android.app.Activity) ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.window.insetsController?.show(WindowInsets.Type.statusBars())
    } else {
        @Suppress("DEPRECATION", "InlinedApi")
        activity.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }
}

private fun hideStatusBar(ctx: Context) {
    val activity = (ctx as? android.app.Activity) ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.window.insetsController?.hide(WindowInsets.Type.statusBars())
    } else {
        @Suppress("DEPRECATION")
        activity.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE or View.SYSTEM_UI_FLAG_FULLSCREEN
    }
}

// LiveData -> Compose helper that allows nullable
@Composable
private fun <T> androidx.lifecycle.LiveData<T>.observeAsStateNullable(): androidx.compose.runtime.State<T?> {
    val state = remember { mutableStateOf<T?>(this.value) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(this, owner) {
        val observer = androidx.lifecycle.Observer<T> { value -> state.value = value }
        observe(owner, observer)
        onDispose { removeObserver(observer) }
    }
    return state
}

/** Glass: clock and date float a little off the wallpaper, a soft shadow below them. */
private val GLASS_LIFT = androidx.compose.ui.graphics.Shadow(
    color = Color.Black.copy(alpha = 0.35f),
    offset = androidx.compose.ui.geometry.Offset(0f, 6f),
    blurRadius = 18f,
)
