package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

private sealed class SettingsSubScreen {
    object Main : SettingsSubScreen()
    object Personalization : SettingsSubScreen()
    object Gestures : SettingsSubScreen()
    object Search : SettingsSubScreen()
    object AI : SettingsSubScreen()
    object LifeOS : SettingsSubScreen()
    object System : SettingsSubScreen()
    object HiddenApps : SettingsSubScreen()
    object PausedApps : SettingsSubScreen()
    object Backup : SettingsSubScreen()
}

@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    prefs: Prefs,
    notificationPermissionLauncher: ActivityResultLauncher<String>,
    onNavigateToHabits: () -> Unit,
    onNavigateToSetup: () -> Unit,
    onNavigateToSpendSetup: () -> Unit,
    onNavigateToChatGpt: () -> Unit,
    onMeetYourBot: () -> Unit,
    chatGptState: ChatGptUiState,
    onRefreshChatGpt: () -> Unit,
    onSelectChatGptModel: (String) -> Unit,
    onSelectChatGptReasoning: (String) -> Unit,
    onSignOutChatGpt: () -> Unit,
) {
    val privacyMode = remember { mutableStateOf(prefs.privacyMode) }
    var currentScreen by remember { mutableStateOf<SettingsSubScreen>(SettingsSubScreen.Main) }
    var hiddenApps by remember { mutableStateOf(viewModel.hiddenApps.value) }
    val context = androidx.compose.ui.platform.LocalContext.current

    // First settings open: show about dialog
    remember {
        if (prefs.firstSettingsOpen) {
            viewModel.showDialog.postValue(Constants.Dialog.ABOUT)
            prefs.firstSettingsOpen = false
        }
        true
    }

    // Pro message
    remember {
        if (prefs.proMessageShown.not() && prefs.userState == Constants.UserState.SHARE) {
            prefs.proMessageShown = true
            viewModel.showDialog.postValue(Constants.Dialog.PRO_MESSAGE)
        }
        true
    }

    // Observe isFtwDefault to increment hint counter
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = androidx.lifecycle.Observer<Boolean> { isDefault ->
            if (isDefault) prefs.toShowHintCounter += 1
        }
        val hiddenAppsObserver = androidx.lifecycle.Observer<List<AppModel>?> {
            hiddenApps = it
        }
        viewModel.isFtwDefault.observe(lifecycleOwner, observer)
        viewModel.hiddenApps.observe(lifecycleOwner, hiddenAppsObserver)
        onDispose {
            viewModel.isFtwDefault.removeObserver(observer)
            viewModel.hiddenApps.removeObserver(hiddenAppsObserver)
        }
    }
    LaunchedEffect(viewModel) { viewModel.getHiddenApps() }

    // Back navigation: return to main menu from sub-screens
    if (currentScreen != SettingsSubScreen.Main) {
        BackHandler {
            currentScreen = if (currentScreen == SettingsSubScreen.HiddenApps || currentScreen == SettingsSubScreen.PausedApps) {
                SettingsSubScreen.System
            } else {
                SettingsSubScreen.Main
            }
        }
    }

    CompositionLocalProvider(LocalPrivacyMode provides privacyMode) {
        AnimatedContent(
            targetState = currentScreen,
            label = "settings_nav",
            transitionSpec = {
                val forward = when {
                    initialState == SettingsSubScreen.Main -> true
                    initialState == SettingsSubScreen.System && targetState == SettingsSubScreen.HiddenApps -> true
                    initialState == SettingsSubScreen.System && targetState == SettingsSubScreen.PausedApps -> true
                    else -> false
                }
                val dir = if (forward) 1 else -1
                val spec = tween<androidx.compose.ui.unit.IntOffset>(durationMillis = 200)
                val fade = tween<Float>(durationMillis = 200)
                (slideInHorizontally(spec) { w -> dir * w / 6 } + fadeIn(fade)) togetherWith
                    (slideOutHorizontally(spec) { w -> -dir * w / 6 } + fadeOut(fade))
            },
        ) { screen ->
            when (screen) {
                SettingsSubScreen.Main -> SettingsMainMenu(
                    prefs = prefs,
                    onNavigate = { currentScreen = it },
                    onNavigateToHabits = onNavigateToHabits,
                    onNavigateToSetup = onNavigateToSetup,
                )
                SettingsSubScreen.Personalization -> PersonalizationScreen(
                    prefs = prefs,
                    viewModel = viewModel,
                )
                SettingsSubScreen.Gestures -> GesturesScreen(
                    prefs = prefs,
                    viewModel = viewModel,
                )
                SettingsSubScreen.Search -> SearchScreen(
                    prefs = prefs,
                    viewModel = viewModel,
                )
                SettingsSubScreen.AI -> ChatGptSettingsScreen(
                    prefs = prefs,
                    state = chatGptState,
                    onOpenChat = onNavigateToChatGpt,
                    onMeetYourBot = onMeetYourBot,
                    onRefresh = onRefreshChatGpt,
                    onSelectModel = onSelectChatGptModel,
                    onSelectReasoning = onSelectChatGptReasoning,
                    onSignOut = onSignOutChatGpt,
                )
                SettingsSubScreen.LifeOS -> LifeOsScreen(
                    prefs = prefs,
                    viewModel = viewModel,
                    notificationPermissionLauncher = notificationPermissionLauncher,
                    onNavigateToSpendSetup = onNavigateToSpendSetup,
                )
                SettingsSubScreen.System -> SystemScreen(
                    prefs = prefs,
                    viewModel = viewModel,
                    hiddenAppCount = hiddenApps?.size ?: prefs.hiddenApps.size,
                    onOpenHiddenApps = {
                        viewModel.getHiddenApps()
                        currentScreen = SettingsSubScreen.HiddenApps
                    },
                    onOpenPausedApps = {
                        viewModel.getAppList()
                        currentScreen = SettingsSubScreen.PausedApps
                    },
                )
                SettingsSubScreen.PausedApps -> PausedAppsScreen(viewModel = viewModel)
                SettingsSubScreen.HiddenApps -> HiddenAppsScreen(
                    apps = hiddenApps,
                    appLabelGravity = prefs.appLabelAlignment,
                    onOpenApp = viewModel::openHiddenApp,
                )
                SettingsSubScreen.Backup -> BackupScreen(
                    prefs = prefs,
                    // Recreate so attachBaseContext and onCreate re-read the
                    // restored Prefs (text scale, font, ink, currency, aliases).
                    onRestoreFinished = { (context as? android.app.Activity)?.recreate() },
                )
            }
        }
    }
}

@Composable
private fun SettingsMainMenu(
    prefs: Prefs,
    onNavigate: (SettingsSubScreen) -> Unit,
    onNavigateToHabits: () -> Unit,
    onNavigateToSetup: () -> Unit,
) {
    // Dynamic subtitles
    val themeLabel = when (prefs.appTheme) {
        AppCompatDelegate.MODE_NIGHT_YES -> "Dark"
        AppCompatDelegate.MODE_NIGHT_NO -> "Light"
        else -> "System"
    }
    val alignLabel = when (prefs.homeAlignment) {
        Gravity.START -> "Left"
        Gravity.END -> "Right"
        else -> "Center"
    }
    val personalizationSub = "$themeLabel · ${prefs.homeAppsNum} apps · $alignLabel"

    val swipeDown = if (prefs.swipeDownAction == Constants.SwipeDownAction.NOTIFICATIONS) "Notifications" else "Search"
    val gesturesSub = "Swipe down: $swipeDown"

    val shortcutsSub = when {
        !prefs.drawerShortcutsEnabled -> "Shortcuts off"
        prefs.drawerShortcutScope == com.vkpdeveloper.ftw.config.SearchConfig.SHORTCUT_SCOPE_SELECTED -> {
            val count = prefs.drawerShortcutEnabledPackages.size
            if (count == 0) "Shortcuts on · no apps selected" else "Shortcuts on · $count apps selected"
        }
        prefs.drawerShortcutDisabledPackages.isEmpty() -> "Shortcuts on · all apps"
        else -> "Shortcuts on · ${prefs.drawerShortcutDisabledPackages.size} apps hidden"
    }

    val financeSub = if (prefs.budgetIncome > 0) "Budget set · Spents active" else "Spents & Budget"

    // Live capability count for the Setup hub row.
    val context = androidx.compose.ui.platform.LocalContext.current

    val systemSub = if (FtwRoot.isCustom(context)) "Root synced to your folder" else "Root in app storage"

    val setupCaps = com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability.entries
    val setupOn = setupCaps.count {
        com.vkpdeveloper.ftw.onboarding.PermissionStatus.isGranted(context, prefs, it)
    }
    val setupSub = "$setupOn of ${setupCaps.size} capabilities on"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        Spacer(Modifier.height(8.dp))

        MenuRow(
            title = "Personalization",
            subtitle = personalizationSub,
            onClick = { onNavigate(SettingsSubScreen.Personalization) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "Gestures",
            subtitle = gesturesSub,
            onClick = { onNavigate(SettingsSubScreen.Gestures) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "Search",
            subtitle = shortcutsSub,
            onClick = { onNavigate(SettingsSubScreen.Search) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "AI",
            subtitle = if (prefs.chatGptEnabled) "Enabled" else "Not connected",
            onClick = { onNavigate(SettingsSubScreen.AI) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "Finance",
            subtitle = financeSub,
            onClick = { onNavigate(SettingsSubScreen.LifeOS) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "Habits",
            subtitle = "Daily tracking",
            onClick = { onNavigateToHabits() },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "System",
            subtitle = systemSub,
            onClick = { onNavigate(SettingsSubScreen.System) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "Backup",
            // Read from the controller, not prefs: SharedPreferences reads don't
            // recompose, so a just-finished backup would show a stale subtitle.
            subtitle = com.vkpdeveloper.ftw.backup.BackupController.menuSubtitle(context),
            onClick = { onNavigate(SettingsSubScreen.Backup) },
        )

        Spacer(Modifier.height(14.dp))

        MenuRow(
            title = "Setup",
            subtitle = setupSub,
            onClick = { onNavigateToSetup() },
        )

        Spacer(Modifier.height(64.dp))
    }
}
