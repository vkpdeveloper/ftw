package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    prefs: Prefs,
    notificationPermissionLauncher: ActivityResultLauncher<String>,
    onNavigateToWorkflows: () -> Unit,
    onNavigateToHabits: () -> Unit,
    onNavigateToSetup: () -> Unit,
) {
    val context = LocalContext.current

    // Privacy mode shared across all amount-displaying composables
    val privacyMode = remember { mutableStateOf(prefs.privacyMode) }

    // Accordion expanded states
    var spentsExpanded by remember { mutableStateOf(false) }
    var budgetExpanded by remember { mutableStateOf(false) }
    var subscriptionsExpanded by remember { mutableStateOf(false) }
    var aiExpanded by remember { mutableStateOf(false) }
    var homeExpanded by remember { mutableStateOf(false) }
    var glanceExpanded by remember { mutableStateOf(false) }
    var appearanceExpanded by remember { mutableStateOf(false) }
    var gesturesExpanded by remember { mutableStateOf(false) }
    var systemExpanded by remember { mutableStateOf(false) }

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
    DisposableEffect(viewModel) {
        val observer = androidx.lifecycle.Observer<Boolean> { isDefault ->
            if (isDefault) prefs.toShowHintCounter += 1
        }
        viewModel.isFtwDefault.observe(lifecycleOwner, observer)
        onDispose { viewModel.isFtwDefault.removeObserver(observer) }
    }



    CompositionLocalProvider(LocalPrivacyMode provides privacyMode) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(FtwTheme.colors.primaryShadeDark)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            SpentsSection(
                expanded = spentsExpanded,
                onToggle = { spentsExpanded = !spentsExpanded },
                viewModel = viewModel,
                prefs = prefs,
                onNavigateToSetup = onNavigateToSetup,
            )

            Spacer(Modifier.height(12.dp))

            BudgetSection(
                expanded = budgetExpanded,
                onToggle = { budgetExpanded = !budgetExpanded },
                prefs = prefs,
                notificationPermissionLauncher = notificationPermissionLauncher,
            )

            Spacer(Modifier.height(12.dp))

            SubscriptionsSection(
                expanded = subscriptionsExpanded,
                onToggle = { subscriptionsExpanded = !subscriptionsExpanded },
            )

            if (AiAppDetector.hasAny()) {
                Spacer(Modifier.height(12.dp))

                AiSection(
                    expanded = aiExpanded,
                    onToggle = { aiExpanded = !aiExpanded },
                    prefs = prefs,
                )
            }

            Spacer(Modifier.height(12.dp))

            HomeSection(
                expanded = homeExpanded,
                onToggle = { homeExpanded = !homeExpanded },
                prefs = prefs,
                viewModel = viewModel,
            )

            Spacer(Modifier.height(12.dp))

            GlanceSection(
                expanded = glanceExpanded,
                onToggle = { glanceExpanded = !glanceExpanded },
                prefs = prefs,
            )

            Spacer(Modifier.height(12.dp))

            AppearanceSection(
                expanded = appearanceExpanded,
                onToggle = { appearanceExpanded = !appearanceExpanded },
                prefs = prefs,
                viewModel = viewModel,
            )

            Spacer(Modifier.height(12.dp))

            GesturesSection(
                expanded = gesturesExpanded,
                onToggle = { gesturesExpanded = !gesturesExpanded },
                prefs = prefs,
                viewModel = viewModel,
            )

            Spacer(Modifier.height(12.dp))

            SystemSection(
                expanded = systemExpanded,
                onToggle = { systemExpanded = !systemExpanded },
                prefs = prefs,
                viewModel = viewModel,
                onNavigateToWorkflows = onNavigateToWorkflows,
                onNavigateToHabits = onNavigateToHabits,
                onNavigateToSetup = onNavigateToSetup,
            )

            Spacer(Modifier.height(64.dp))
        }
    }
}
