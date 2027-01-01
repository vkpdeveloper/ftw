package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.helper.openAppInfo
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.helper.uninstall
import com.vkpdeveloper.ftw.notifications.NotifiedApps
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskWhen
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.screens.HeldTask
import com.vkpdeveloper.ftw.ui.compose.screens.HomeUiState
import com.vkpdeveloper.ftw.ui.compose.screens.TaskLeave
import com.vkpdeveloper.ftw.ui.compose.screens.deleteTask
import com.vkpdeveloper.ftw.ui.compose.screens.moveTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The pill a long-press on empty space brings up, above the dock. */
@Composable
internal fun BoxScope.HomeEditPrompt(
    ui: HomeUiState,
    homeView: HomeView,
    editingHome: Boolean,
    editingWidgets: Boolean,
    dockActive: Boolean,
    dockTop: Dp,
    onEdit: () -> Unit,
) {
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
                onEdit()
            },
        )
    }
}

/** The first-run tour at [step]. */
@Composable
internal fun HomeTourSteps(
    ui: HomeUiState,
    prefs: Prefs,
    viewModel: MainViewModel,
    step: TourStep,
    emptyHome: Boolean,
    dockViews: List<HomeView>,
    goToTourStep: (TourStep?) -> Unit,
    endTour: () -> Unit,
) {
    val context = LocalContext.current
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

/** Ticks apps that are not on home yet, and adds them all at once. */
@Composable
internal fun PickEssentials(
    ui: HomeUiState,
    prefs: Prefs,
    viewModel: MainViewModel,
    essentials: List<EssentialApp>,
    appList: List<AppModel>?,
) {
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

/**
 * Long-press sheet for any app on the home surface.
 * AnimatedContent keeps the outgoing target composed through its exit;
 * the sheet animates its own scrim and panel. No size transform: the
 * default one grows the container from the empty state, clipping the
 * sheet so it seemed to open out of a corner.
 */
@Composable
internal fun HeldAppSheet(
    ui: HomeUiState,
    prefs: Prefs,
    viewModel: MainViewModel,
    homeView: HomeView,
    notified: State<Map<String, Long>>,
) {
    val context = LocalContext.current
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
}

@Composable
internal fun HeldLinkSheet(ui: HomeUiState, viewModel: MainViewModel) {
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
}

@Composable
internal fun HeldShortcutSheet(ui: HomeUiState, viewModel: MainViewModel) {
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
}

@Composable
internal fun HeldTaskSheet(
    ui: HomeUiState,
    coroutineScope: CoroutineScope,
    tasksRepo: TasksRepository,
    is24Hour: Boolean,
    onEdit: (HeldTask) -> Unit,
) {
    val context = LocalContext.current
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
                    onEdit(held)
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
