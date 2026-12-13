package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeApps
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.DeepModeTime
import com.vkpdeveloper.ftw.helper.DeepWorkSession
import com.vkpdeveloper.ftw.helper.FocusWeek
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.ui.compose.screens.home.DockSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How many past sessions Focus lists. */
private const val HISTORY_ROWS = 10

/**
 * Settings > Focus: start deep mode, the length it starts with, what it
 * blocks, and the sessions done so far.
 */
@Composable
fun FocusPage(
    prefs: Prefs,
    onEnable: EnableCapability,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onOpenApps: () -> Unit,
) {
    val context = LocalContext.current
    var minutes by remember { mutableIntStateOf(DeepModeTime.defaultLength(prefs.deepModeDefaultMinutes)) }
    var blocked by remember { mutableStateOf(DeepModeManager.blockedApps(context)) }
    val installed by produceState<Int?>(null, blocked) {
        value = withContext(Dispatchers.Default) { DeepModeManager.installedBlockedCount(context) }
    }
    val sessions by produceState<List<DeepWorkSession>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { DeepModeManager.readSessions(context) }.getOrDefault(emptyList()) }
    }

    SettingsPage(title = "Focus", onBack = onBack) {
        SettingsCard(label = "Deep mode") {
            ActionRow("Deep mode", "Start", subtitle = "Do Not Disturb on and your chosen apps blocked") {
                val missing = SystemCommandHelper.missingCapability(context, SystemCommandHelper.ID_DEEP_MODE_ON)
                if (missing != null) onEnable(missing, "Deep mode needs it to turn on Do Not Disturb.") else onStart()
            }
            ChoiceRow(
                title = "Default length",
                options = DeepModeTime.LENGTHS.map { "$it min" },
                selected = DeepModeTime.LENGTHS.indexOf(minutes),
                onSelect = { index ->
                    minutes = DeepModeTime.LENGTHS[index]
                    prefs.deepModeDefaultMinutes = minutes
                },
            )
            NavRow("Blocked apps", value = installed?.toString(), onClick = onOpenApps)
            SwitchRow(
                "Allow messaging apps",
                DeepModeApps.allowsMessaging(blocked),
                subtitle = "Calls follow your Do Not Disturb settings",
            ) { on ->
                blocked = DeepModeApps.withMessaging(blocked, on)
                DeepModeManager.setBlockedApps(context, blocked)
            }
        }
        FocusHistory(sessions)
    }
}

@Composable
private fun FocusHistory(sessions: List<DeepWorkSession>?) {
    if (sessions == null) return
    if (sessions.isEmpty()) {
        SettingsNote("Finished sessions show here.")
        return
    }
    val week = remember(sessions) { FocusWeek.minutesThisWeek(sessions, System.currentTimeMillis()) }
    val recent = remember(sessions) { sessions.asReversed().take(HISTORY_ROWS) }
    SettingsCard(label = "History") {
        ValueRow("This week", FocusWeek.duration(week))
        recent.forEach { session ->
            ValueRow(
                title = session.goal ?: "Deep mode",
                value = FocusWeek.duration(session.totalMinutes),
                subtitle = sessionDay(session.startedAt),
            )
        }
    }
}

/** "Mon 9 Dec", or null when the start can't be read. */
private fun sessionDay(startedAt: String): String? =
    FocusWeek.parse(startedAt)?.let { SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(it)) }

/**
 * Settings > Focus > Blocked apps: every app with a switch, the blocked ones
 * first. Until something is changed here, deep mode blocks the usual social,
 * video and messaging apps.
 */
@Composable
fun FocusAppsPage(viewModel: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { viewModel.getAppList() }
    var blocked by remember { mutableStateOf(DeepModeManager.blockedApps(context)) }
    val query by DockSearch.remember("Search apps")
    // CalmOS itself is never blocked, so it is not listed.
    val apps = rememberSwitchApps(rememberAppList(viewModel), selected = blocked, exclude = setOf(context.packageName))
    val shown = remember(apps, query) {
        val text = query.trim()
        apps?.filter { text.isEmpty() || it.appLabel.contains(text, ignoreCase = true) }
    }
    fun save(next: Set<String>) {
        blocked = next
        DeepModeManager.setBlockedApps(context, next)
    }

    LazySettingsPage(title = "Blocked apps", onBack = onBack) {
        if (query.isBlank()) {
            item(key = "note") { SettingsNote("Deep mode keeps these closed until it ends.") }
        }
        if (!shown.isNullOrEmpty()) {
            item(key = "all") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val packages = shown.map { it.appPackage }
                    PillButton("Select all") { save(blocked + packages) }
                    PillButton("Deselect all") { save(blocked - packages.toSet()) }
                }
            }
        }
        if (shown != null && shown.isEmpty()) {
            item(key = "none") { SettingsNote("No apps match") }
        }
        appSwitchItems(
            apps = shown,
            selected = blocked,
            onToggle = { app -> save(DeepModeApps.toggle(blocked, app.appPackage)) },
        )
    }
}
