package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.launch

@Composable
fun SystemScreen(
    prefs: Prefs,
    viewModel: MainViewModel,
    onNavigateToWorkflows: () -> Unit,
    onNavigateToHabits: () -> Unit,
    onNavigateToSetup: () -> Unit,
) {
    var systemExpanded by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        FtwText(text = "System", style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(20.dp))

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SystemSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
    onNavigateToWorkflows: () -> Unit,
    onNavigateToHabits: () -> Unit,
    onNavigateToSetup: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val privacyMode = LocalPrivacyMode.current
    var moneyLogStatus by remember {
        mutableStateOf(if (prefs.moneyLogDirectoryUri.isBlank()) "Select" else "Selected")
    }
    var privacyStatus by remember {
        mutableStateOf(context.getString(if (prefs.privacyMode) R.string.on else R.string.off))
    }
    var tipsStatus by remember {
        mutableStateOf(context.getString(if (prefs.tipsEnabled) R.string.on else R.string.off))
    }

    AccordionSection(title = "System", expanded = expanded, onToggle = onToggle) {
        // Setup hub — list of every optional capability and its status.
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { onNavigateToSetup() }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(text = "Setup", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Open", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Root (money log directory)
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    context.startActivity(
                        Intent(context, com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity::class.java)
                    )
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Root", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = moneyLogStatus, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Refresh config
        Box(
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        if (prefs.moneyLogDirectoryUri.isBlank()) {
                            context.showToast("Set root first")
                            return@combinedClickable
                        }
                        scope.launch {
                            val config = AppConfigStore.refresh(context)
                            if (config == null) {
                                context.showToast("config.json not found — set Root then try again")
                                return@launch
                            }
                            context.showToast("Config reloaded")
                            (context as? Activity)?.recreate()
                        }
                    },
                    onLongClick = { onNavigateToWorkflows() },
                )
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Refresh config", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Run", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Workflows
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { onNavigateToWorkflows() }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Workflows", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Open", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Habits
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { onNavigateToHabits() }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Habits", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Open", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Privacy toggle
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    prefs.privacyMode = !prefs.privacyMode
                    privacyMode.value = prefs.privacyMode
                    privacyStatus = context.getString(if (prefs.privacyMode) R.string.on else R.string.off)
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Privacy", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = privacyStatus, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Daily tip toggle. Re-enables the once-a-day launcher tip dialog
        // after the user opted out via "Don't show again". Mirrored to
        // config.json by AppConfigStore.
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    prefs.tipsEnabled = !prefs.tipsEnabled
                    tipsStatus = context.getString(if (prefs.tipsEnabled) R.string.on else R.string.off)
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Daily tip", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = tipsStatus, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
    }
}
