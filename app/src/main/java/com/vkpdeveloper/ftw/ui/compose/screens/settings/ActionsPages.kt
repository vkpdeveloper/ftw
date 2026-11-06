package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.actions.ActionsConfig
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.actions.ScheduledAsk
import com.vkpdeveloper.ftw.actions.ScheduledAsks
import com.vkpdeveloper.ftw.actions.Errand
import com.vkpdeveloper.ftw.actions.Errands
import com.vkpdeveloper.ftw.actions.WritingStyle
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import androidx.compose.runtime.DisposableEffect
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import androidx.compose.ui.Modifier
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.launch

/** On "What AI can use": how long notification text is kept for AI. */
@Composable
fun NotificationHistoryCard(onOpen: (SettingsPane) -> Unit) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(ActionsSettings(context).config) }
    var notificationsOn by remember { mutableStateOf(AiGate.allows(context, AiScope.NOTIFICATIONS)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        config = ActionsSettings(context).config
        notificationsOn = AiGate.allows(context, AiScope.NOTIFICATIONS)
    }
    SettingsCard {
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

/**
 * Let important things through (N35): during Do Not Disturb and deep mode,
 * people and words on the list, calls, a delivery or ride at the door and
 * bank fraud alerts still ring once and stay in the shade.
 */
@Composable
fun LetThroughPage(prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ActionsSettings(context) }
    var config by remember { mutableStateOf(settings.config) }
    var adding by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<PermissionStatus.Capability?>(null) }
    fun save(next: ActionsConfig) {
        settings.config = next
        config = next
    }
    fun missing() = LET_THROUGH_NEEDS.firstOrNull { !PermissionStatus.isGranted(context, prefs, it) }
    fun ask(capability: PermissionStatus.Capability) {
        asked = capability
        onEnable(capability, LET_THROUGH_REASONS.getValue(capability))
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val waited = asked ?: return@LifecycleEventEffect
        asked = null
        when (val next = missing()) {
            null -> save(settings.config.copy(letImportantThrough = true))
            waited -> Unit
            else -> ask(next)
        }
    }

    SettingsPage(title = "Let important things through", onBack = onBack) {
        SettingsCard {
            SwitchRow("Let important things through", config.letImportantThrough) { on ->
                val next = missing()
                if (on && next != null) ask(next) else save(config.copy(letImportantThrough = on))
            }
        }
        SettingsCard(label = "Always let through") {
            config.alwaysLetThrough.forEach { entry ->
                ActionRow(entry, action = "Remove") { save(config.copy(alwaysLetThrough = config.alwaysLetThrough - entry)) }
            }
            AddRow("Add person or word") { adding = true }
        }
        SettingsNote("Calls, a delivery or ride at the door and bank fraud alerts also get through.")
    }

    if (adding) {
        EditValueSheet(
            title = "Always let through",
            initial = "",
            hint = "Amma, or door, urgent",
            onDismiss = { adding = false },
            onSave = { value ->
                adding = false
                val entry = value.trim()
                if (entry.isNotEmpty()) save(config.copy(alwaysLetThrough = (config.alwaysLetThrough + entry).distinct().take(50)))
            },
        )
    }
}

private val LET_THROUGH_NEEDS = listOf(
    PermissionStatus.Capability.NOTIFICATION_LISTENER,
    PermissionStatus.Capability.DND_ACCESS,
    PermissionStatus.Capability.POST_NOTIFICATIONS,
)

private val LET_THROUGH_REASONS = mapOf(
    PermissionStatus.Capability.NOTIFICATION_LISTENER to "To see what arrives during Do Not Disturb, ftw needs notification access.",
    PermissionStatus.Capability.DND_ACCESS to "To ring for important ones during Do Not Disturb, ftw needs Do Not Disturb access.",
    PermissionStatus.Capability.POST_NOTIFICATIONS to "To ring for important ones, ftw needs to post notifications.",
)

/**
 * Deliver in batches (N36): notifications that can wait arrive together at
 * these times. Calls, codes and starred people still come right away.
 */
@Composable
fun BatchesPage(prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ActionsSettings(context) }
    var config by remember { mutableStateOf(settings.config) }
    var adding by remember { mutableStateOf<String?>(null) }
    val is24 = remember { android.text.format.DateFormat.is24HourFormat(context) }
    fun save(next: ActionsConfig) {
        settings.config = next
        config = next
        com.vkpdeveloper.ftw.notifications.NotificationBatches.arm(context)
    }
    fun missing() = BATCH_NEEDS.firstOrNull { !PermissionStatus.isGranted(context, prefs, it) }

    SettingsPage(title = "Deliver in batches", onBack = onBack) {
        SettingsCard(label = "Times") {
            config.batchTimes.forEach { time ->
                ActionRow(clockLabel(time, is24), action = "Remove") { save(config.copy(batchTimes = config.batchTimes - time)) }
            }
            if (config.batchTimes.size < 6) {
                AddRow("Add time") {
                    when (val need = missing()) {
                        null -> adding = if (config.batchTimes.isEmpty()) "12:30" else "18:00"
                        PermissionStatus.Capability.NOTIFICATION_LISTENER ->
                            onEnable(need, "To hold notifications until your times, ftw needs to see them arrive.")
                        else -> onEnable(need, "To bring them back together, ftw needs to post one notification.")
                    }
                }
            }
        }
        SettingsCard {
            ValueRow("Right away", "Calls, codes, starred")
        }
    }

    adding?.let { start ->
        var time by remember { mutableStateOf(start) }
        com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet(onDismiss = { adding = null }, title = "Add time") {
            TimeInput(time) { time = it }
            SolidButton("Save", modifier = androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                adding = null
                save(config.copy(batchTimes = (config.batchTimes + time).distinct().sorted()))
            }
        }
    }
}

private fun clockLabel(time: String, is24: Boolean): String {
    if (is24) return time
    val (hour, minute) = time.split(':').map(String::toInt)
    return "${(hour + 11) % 12 + 1}:${minute.toString().padStart(2, '0')} ${if (hour < 12) "am" else "pm"}"
}

private val BATCH_NEEDS = listOf(
    PermissionStatus.Capability.NOTIFICATION_LISTENER,
    PermissionStatus.Capability.POST_NOTIFICATIONS,
)

/** Settings > AI > How you write (N42): a style for messages FTW words for you. */
@Composable
fun WritingPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ActionsSettings(context) }
    var style by remember { mutableStateOf(settings.config.writing) }
    var editing by remember { mutableStateOf<String?>(null) }
    fun save(next: WritingStyle) {
        settings.update { it.copy(writing = next) }
        style = settings.config.writing
    }

    SettingsPage(title = "How you write", onBack = onBack) {
        SettingsCard {
            NavRow("With friends", value = style.friends.ifBlank { null }) { editing = "friends" }
            NavRow("At work", value = style.work.ifBlank { null }) { editing = "work" }
            NavRow("Never say", value = style.neverSay.joinToString(", ").ifBlank { null }) { editing = "never" }
        }
        SettingsNote("Used for replies and messages FTW drafts. Leave any of them empty.")
    }

    when (editing) {
        "friends" -> EditValueSheet(
            title = "With friends",
            initial = style.friends,
            hint = "short, lowercase, lots of haha",
            onDismiss = { editing = null },
            onSave = { save(style.copy(friends = it.trim().take(200))); editing = null },
        )
        "work" -> EditValueSheet(
            title = "At work",
            initial = style.work,
            hint = "brief and polite, no emoji",
            onDismiss = { editing = null },
            onSave = { save(style.copy(work = it.trim().take(200))); editing = null },
        )
        "never" -> EditValueSheet(
            title = "Never say",
            initial = style.neverSay.joinToString(", "),
            hint = "Certainly, Kindly, Hope this helps",
            note = "Separate with commas.",
            onDismiss = { editing = null },
            onSave = { text ->
                save(style.copy(neverSay = text.split(',').map(String::trim).filter(String::isNotEmpty).map { it.take(60) }.distinct().take(20)))
                editing = null
            },
        )
    }
}

/** Settings > AI > Errands (N64): what the assistant is looking into, and what it found. */
@Composable
fun ErrandsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var errands by remember { mutableStateOf(Errands.list(context)) }
    var open by remember { mutableStateOf<Errand?>(null) }
    DisposableEffect(Unit) {
        val stop = Errands.register(context) { errands = Errands.list(context) }
        onDispose { stop() }
    }

    SettingsPage(title = "Errands", onBack = onBack) {
        if (errands.isEmpty()) {
            SettingsNote("Ask the assistant to look into something and it shows here while it works.")
        } else {
            SettingsCard {
                errands.forEach { errand ->
                    val state = when (errand.state) {
                        Errand.State.RUNNING -> "Working"
                        Errand.State.DONE -> "Done"
                        Errand.State.FAILED -> "Didn't finish"
                    }
                    NavRow(errand.prompt, value = state) {
                        val chat = errand.chatId
                        if (chat != null) context.startActivity(AssistantHandoff.chatIntent(context, chat)) else open = errand
                    }
                }
            }
        }
    }

    open?.let { errand ->
        FtwSheet(onDismiss = { open = null }, title = errand.prompt) {
            GhostButton(if (errand.state == Errand.State.RUNNING) "Stop" else "Remove", modifier = Modifier.padding(top = 12.dp)) {
                Errands.remove(context, errand.id)
                open = null
            }
        }
    }
}

/** Settings > AI > Scheduled (N73): one row per ask; tap for Ask now, Pause, Delete. */
@Composable
fun ScheduledPage(prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ActionsSettings(context) }
    var config by remember { mutableStateOf(settings.config) }
    var open by remember { mutableStateOf<ScheduledAsk?>(null) }
    var adding by remember { mutableStateOf(false) }
    val is24 = remember { android.text.format.DateFormat.is24HourFormat(context) }
    fun save(next: List<ScheduledAsk>) {
        settings.update { it.copy(scheduled = next) }
        config = settings.config
        ScheduledAsks.sync(context)
    }

    SettingsPage(title = "Scheduled", onBack = onBack) {
        if (config.scheduled.isNotEmpty()) {
            SettingsCard {
                config.scheduled.forEach { ask ->
                    NavRow(ask.prompt, value = if (ask.paused) "Paused" else null, subtitle = ScheduledAsks.label(ask, is24)) { open = ask }
                }
            }
        }
        if (config.scheduled.size < ScheduledAsks.MAX) {
            SettingsCard {
                AddRow("Add a scheduled ask") {
                    if (PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.POST_NOTIFICATIONS)) adding = true
                    else onEnable(PermissionStatus.Capability.POST_NOTIFICATIONS, "Answers arrive as a notification.")
                }
            }
        }
    }

    open?.let { ask ->
        FtwSheet(onDismiss = { open = null }, title = ask.prompt) {
            SheetText(ScheduledAsks.label(ask, is24))
            SolidButton("Ask now", modifier = Modifier.padding(top = 12.dp)) {
                ScheduledAsks.askNow(context, ask.id)
                open = null
                FtwToast.show(context, ToastMessage("Asking now. The answer arrives as a notification."))
            }
            GhostButton(if (ask.paused) "Resume" else "Pause", modifier = Modifier.padding(top = 8.dp)) {
                save(config.scheduled.map { if (it.id == ask.id) it.copy(paused = !it.paused) else it })
                open = null
            }
            GhostButton("Delete", modifier = Modifier.padding(top = 8.dp)) {
                save(config.scheduled.filterNot { it.id == ask.id })
                open = null
            }
        }
    }

    if (adding) {
        var days by remember { mutableStateOf((1..7).toSet()) }
        var monthly by remember { mutableStateOf(false) }
        var time by remember { mutableStateOf("20:00") }
        var editingTime by remember { mutableStateOf(false) }
        EditValueSheet(
            title = "Add a scheduled ask",
            initial = "",
            hint = "How did my spending go this week?",
            saveLabel = "Add",
            onDismiss = { adding = false },
            onSave = { prompt ->
                if (prompt.isBlank() || (!monthly && days.isEmpty())) return@EditValueSheet
                val (hour, minute) = time.split(':').map(String::toInt)
                val ask = ScheduledAsk(
                    id = java.util.UUID.randomUUID().toString(),
                    prompt = prompt.take(ScheduledAsk.MAX_PROMPT),
                    days = days,
                    hour = hour,
                    minute = minute,
                    monthDay = if (monthly) 1 else 0,
                )
                save(config.scheduled + ask)
                adding = false
            },
            extra = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                    listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, letter ->
                        val day = i + 1
                        FtwChip(letter, !monthly && day in days, Modifier.weight(1f), dim = monthly) {
                            monthly = false
                            days = if (day in days) days - day else days + day
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    FtwChip("1st of the month", selected = monthly) { monthly = !monthly }
                    FtwChip("At ${com.vkpdeveloper.ftw.tasks.TaskWhen.time(time, is24)}", selected = editingTime) { editingTime = !editingTime }
                }
                if (editingTime) TimeInput(time) { time = it }
            },
        )
    }
}
