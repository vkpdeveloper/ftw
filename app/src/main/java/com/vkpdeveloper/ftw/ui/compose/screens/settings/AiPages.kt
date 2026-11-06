package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.AiLog
import com.vkpdeveloper.ftw.ai.AiProviderId
import com.vkpdeveloper.ftw.ai.AiReceipts
import com.vkpdeveloper.ftw.ai.AiReceiptEntry
import com.vkpdeveloper.ftw.ai.AiRequestEntry
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.launch
import java.util.Date

/** Asks today per surface, the plan left and the daily limit (N12). */
@Composable
fun AiUsagePage(state: ChatGptUiState, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { AiSettings(context) }
    var bySurface by remember { mutableStateOf<Map<AiSurface, Int>?>(null) }
    var limit by remember { mutableStateOf(settings.dailyLimit) }
    var editLimit by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { bySurface = AiLog.bySurface(context) }

    SettingsPage(title = "Usage", onBack = onBack) {
        val used = bySurface?.filterValues { it > 0 }.orEmpty()
        val total = used.values.sum()
        SettingsCard(label = "Today") {
            if (used.isEmpty()) ValueRow("Asks", if (bySurface == null) "" else "None yet")
            used.forEach { (surface, count) ->
                BarRow(surface.label, "$count", count / total.toFloat().coerceAtLeast(1f))
            }
        }
        if (state.usageRemainingPercent != null) PlanUsageCard(state)
        SettingsCard {
            ValueRow(
                "Daily limit",
                if (limit == 0) "None" else "$limit asks",
                subtitle = "Chats don't count",
            ) { editLimit = true }
        }
    }

    if (editLimit) {
        EditValueSheet(
            title = "Daily limit",
            initial = if (limit == 0) "" else "$limit",
            number = true,
            hint = "50",
            note = "Leave empty for no limit.",
            onDismiss = { editLimit = false },
            onSave = {
                settings.dailyLimit = it.trim().toDoubleOrNull()?.toInt() ?: 0
                limit = settings.dailyLimit
                editLimit = false
            },
        )
    }
}

/** What AI can use (N13) and Hide numbers from AI (N15). */
@Composable
fun AiScopesPage(onEnable: EnableCapability, onBack: () -> Unit, onOpen: (SettingsPane) -> Unit) {
    val context = LocalContext.current
    val settings = remember { AiSettings(context) }
    var scopes by remember { mutableStateOf(settings.scopes) }
    var hideNumbers by remember { mutableStateOf(settings.hideNumbers) }

    SettingsPage(title = "What AI can use", onBack = onBack) {
        SettingsCard {
            AiScope.entries.forEach { scope ->
                SwitchRow(scope.label, scope in scopes) { on ->
                    scopes = if (on) scopes + scope else scopes - scope
                    settings.scopes = scopes
                    val capability = scope.capability ?: return@SwitchRow
                    if (on && !PermissionStatus.isGranted(context, Prefs(context), capability)) {
                        onEnable(capability, scope.why)
                    }
                }
            }
        }
        NotificationHistoryCard(onOpen)
        SettingsCard {
            SwitchRow("Hide numbers from AI", hideNumbers, subtitle = "Accounts, phone numbers, codes") {
                hideNumbers = it
                settings.hideNumbers = it
            }
        }
    }
}

/** The phone permission a scope needs before AI can read anything there. */
private val AiScope.capability: PermissionStatus.Capability?
    get() = when (this) {
        AiScope.NOTIFICATIONS -> PermissionStatus.Capability.NOTIFICATION_LISTENER
        AiScope.CONTACTS -> PermissionStatus.Capability.CONTACTS
        AiScope.CALENDAR -> PermissionStatus.Capability.CALENDAR
        else -> null
    }

private val AiScope.why: String
    get() = when (this) {
        AiScope.NOTIFICATIONS -> "AI reads your notifications only when you ask about them."
        AiScope.CONTACTS -> "AI looks up a contact only when you ask it to call or text someone."
        AiScope.CALENDAR -> com.vkpdeveloper.ftw.calendar.CalendarTools.WHY
        else -> ""
    }

/** What was sent to AI and what it did, newest first (N14). */
@Composable
fun AiActivityPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { AiSettings(context) }
    var requests by remember { mutableStateOf<List<AiRequestEntry>>(emptyList()) }
    var receipts by remember { mutableStateOf<List<AiReceiptEntry>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var days by remember { mutableStateOf(settings.activityDays) }
    var open by remember { mutableStateOf<AiRequestEntry?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        requests = AiLog.requests(context)
        receipts = AiReceipts.list(context)
    }
    val time = remember { DateFormat.getTimeFormat(context) }

    SettingsPage(title = "Activity", onBack = onBack) {
        val rows = (requests.map { it.at to it } + receipts.map { it.at to it }).sortedByDescending { it.first }
        if (rows.isEmpty()) {
            SettingsCard { ValueRow("Nothing yet", "") }
        }
        rows.groupBy { dayLabel(it.first) }.forEach { (day, items) ->
            SettingsCard(label = day) {
                items.forEach { (at, item) ->
                    when (item) {
                        is AiRequestEntry -> NavRow("${time.format(Date(at))} · ${surfaceLabel(item.surface)}", subtitle = item.sent.ifBlank { "Your question" }) { open = item }
                        is AiReceiptEntry -> SettingsItem(item.text, subtitle = "${time.format(Date(at))} · ${surfaceLabel(item.surface)}") {
                            if (item.undone) {
                                TrailingValue("Undone")
                            } else if (AiReceipts.canUndo(item)) {
                                Spacer(Modifier.width(12.dp))
                                PillButton("Undo") {
                                    scope.launch {
                                        AiReceipts.undoAndSay(context, item.id)
                                        reload++
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        SettingsCard {
            ChoiceRow(
                title = "Keep for",
                options = KEEP_DAYS.map { if (it == 1) "1 day" else "$it days" },
                selected = KEEP_DAYS.indexOf(days),
                onSelect = {
                    days = KEEP_DAYS[it]
                    settings.activityDays = days
                },
            )
            SettingsItem("Clear", titleColor = DangerColor, onClick = { confirmClear = true })
        }
    }

    open?.let { entry ->
        FtwSheet(onDismiss = { open = null }, title = "${time.format(Date(entry.at))} · ${surfaceLabel(entry.surface)}") {
            SheetText(entry.sent.ifBlank { "Your question" })
            val where = if (entry.local) "Answered on this phone" else "Sent to ${AiProviderId.from(entry.provider)?.label ?: entry.provider}"
            val hidden = if (entry.hidden > 0) "${entry.hidden} numbers hidden" else null
            SheetText(listOfNotNull(where, hidden).joinToString(" · "))
        }
    }
    if (confirmClear) {
        FtwSheet(onDismiss = { confirmClear = false }, title = "Clear activity?") {
            SheetText("Undo stops working for anything AI did before now.")
            SolidButton("Clear", modifier = Modifier.padding(top = 12.dp)) {
                confirmClear = false
                scope.launch {
                    AiLog.clear(context)
                    reload++
                }
            }
        }
    }
}

private val KEEP_DAYS = listOf(1, 7, 30)

private fun surfaceLabel(name: String) = AiSurface.entries.firstOrNull { it.name == name }?.label ?: name

private fun dayLabel(at: Long): String = when {
    DateUtils.isToday(at) -> "Today"
    DateUtils.isToday(at + AiLog.DAY_MS) -> "Yesterday"
    else -> java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(Date(at))
}
