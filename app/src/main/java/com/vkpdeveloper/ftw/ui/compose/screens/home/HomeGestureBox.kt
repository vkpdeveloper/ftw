package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.expandNotificationDrawer
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.profiles.ProfileAuto
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.tips.LauncherTips
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.GestureLabels
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.screens.HomeUiState
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

/**
 * Home's whole surface: the black behind it, and the taps and swipes on its empty space.
 * A plain Box would be inlined, putting [content] in one method with all of HomeScreen's
 * state. That method was past the 10,000 code units Android will compile, so it ran interpreted.
 */
@Composable
internal fun HomeGestureBox(
    ui: HomeUiState,
    prefs: Prefs,
    homeView: HomeView,
    editingHome: Boolean,
    editingWidgets: Boolean,
    profileState: ProfileStore.Snapshot,
    deepModeActive: Boolean,
    onDoubleTapToLock: () -> Unit,
    openSearch: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    // While the task composer is up, the home surface stops acting on swipes and
    // taps entirely. Otherwise the smallest drag while typing (reaching for a
    // key, scrolling the field) reads as a full swipe, opens the app drawer,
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
            .ftwGestures(rootGestures.copy(surface = true)),
        content = content,
    )
}

private val HOME_GESTURE_LABELS = GestureLabels(
    longClick = "Edit home",
    doubleClick = "Lock phone",
    swipeUp = "Open search",
    swipeDown = "Show notifications",
    swipeLeft = "Next profile",
    swipeRight = "Previous profile",
)

/** Puts the day's tip away and moves the catalogue on, so tomorrow brings the next one. */
private fun dismissTip(prefs: Prefs, ui: HomeUiState) {
    val total = LauncherTips.SHOWN.size
    if (total > 0) prefs.tipIndex = (ui.tipCursor.coerceIn(0, total - 1) + 1) % total
    ui.tipShown = false
    ui.tipLineShown = false
}
