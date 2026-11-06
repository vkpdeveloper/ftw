package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.actions.ActionsConfig
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.launch

/** Rows on the AI page for what AI does with notifications and other apps. */
@Composable
fun AiActionsCard(onOpen: (SettingsPane) -> Unit) {
    val context = LocalContext.current
    if (!AiGate.isOn(context)) return
    var config by remember { mutableStateOf(ActionsSettings(context).config) }
    var notificationsOn by remember { mutableStateOf(AiGate.allows(context, AiScope.NOTIFICATIONS)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        config = ActionsSettings(context).config
        notificationsOn = AiGate.allows(context, AiScope.NOTIFICATIONS)
    }
    SettingsCard(label = "What AI can use") {
        NavRow(
            "Notification history",
            value = if (notificationsOn) historyLabel(config.historyDays) else "Off",
            onClick = { onOpen(SettingsPane.NOTIFICATION_HISTORY) },
        )
    }
}

private fun historyLabel(days: Int) = when (days) {
    0 -> "Off"
    1 -> "1 day"
    else -> "$days days"
}

@Composable
fun NotificationHistoryPage(viewModel: MainViewModel, prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { ActionsSettings(context) }
    val ai = remember { AiSettings(context) }
    val access = PermissionStatus.Capability.NOTIFICATION_LISTENER
    var config by remember { mutableStateOf(settings.config) }
    var granted by remember { mutableStateOf(PermissionStatus.isGranted(context, prefs, access)) }
    var useOn by remember { mutableStateOf(AiScope.NOTIFICATIONS in ai.scopes) }
    var waitingForAccess by remember { mutableStateOf(false) }
    var kept by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { kept = runCatching { NotificationHistory.count(context) }.getOrDefault(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = PermissionStatus.isGranted(context, prefs, access)
        if (waitingForAccess && granted) {
            ai.scopes = ai.scopes + AiScope.NOTIFICATIONS
            useOn = true
        }
        waitingForAccess = false
        refresh++
    }
    fun save(next: ActionsConfig) {
        settings.config = next
        config = next
    }
    val apps = rememberAppList(viewModel)

    SettingsPage(title = "Notification history", onBack = onBack) {
        SettingsCard {
            SwitchRow("Let AI read notifications", useOn && granted) { on ->
                when {
                    !on -> {
                        ai.scopes = ai.scopes - AiScope.NOTIFICATIONS
                        useOn = false
                        scope.launch { NotificationHistory.clear(context); refresh++ }
                    }
                    granted -> {
                        ai.scopes = ai.scopes + AiScope.NOTIFICATIONS
                        useOn = true
                    }
                    else -> {
                        waitingForAccess = true
                        onEnable(access, "To sum up and remember notifications, ftw needs to see them as they arrive.")
                    }
                }
            }
            ChoiceRow(
                title = "Keep",
                options = ActionsConfig.HISTORY_DAY_CHOICES.map(::historyLabel),
                selected = ActionsConfig.HISTORY_DAY_CHOICES.indexOf(config.historyDays).coerceAtLeast(0),
                onSelect = { index ->
                    val days = ActionsConfig.HISTORY_DAY_CHOICES[index]
                    save(config.copy(historyDays = days))
                    if (days == 0) scope.launch { NotificationHistory.clear(context); refresh++ }
                },
            )
            ActionRow("Clear now", "Clear", subtitle = if (kept > 0) "$kept kept" else null) {
                scope.launch { NotificationHistory.clear(context); refresh++ }
            }
        }
        SettingsCard(label = "Kept out") {
            ValueRow("Codes and bank messages", "Never kept")
            ValueRow("Apps behind App lock", "Never kept")
        }
        SettingsNote("Kept on this phone only.")
        AppSwitchCard(
            apps = apps,
            selected = config.historyExcluded,
            onToggle = { app ->
                val pkg = app.appPackage
                val excluded = config.historyExcluded
                if (pkg in excluded) {
                    save(config.copy(historyExcluded = excluded - pkg))
                } else {
                    save(config.copy(historyExcluded = excluded + pkg))
                    scope.launch { NotificationHistory.forgetApp(context, pkg); refresh++ }
                }
            },
            exclude = setOf(context.packageName),
            label = "Leave out apps",
        )
    }
}
