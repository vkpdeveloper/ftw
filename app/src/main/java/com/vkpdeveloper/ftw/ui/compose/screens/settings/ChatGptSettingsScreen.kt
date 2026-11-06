package com.vkpdeveloper.ftw.ui.compose.screens.settings

import com.vkpdeveloper.ftw.ai.voice.VoiceSettings
import com.vkpdeveloper.ftw.ai.answer.SettingsPages
import com.vkpdeveloper.ftw.ai.screen.FtwVoiceInteractionService
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiLog
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.ai.AiTrust
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.chatgpt.resetTimeLabel
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import androidx.compose.ui.text.style.TextAlign
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.launch

@Composable
fun AiPage(
    prefs: Prefs,
    state: ChatGptUiState,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onMeetYourBot: () -> Unit,
    onRefresh: () -> Unit,
    onRefreshUsage: () -> Unit,
    onSelectDefaultModel: (String) -> Unit,
    onSelectDefaultReasoning: (String) -> Unit,
    onSignOut: () -> Unit,
    onOpen: (SettingsPane) -> Unit,
    savedChatCount: suspend () -> Int,
    onDeleteAllChats: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember(state.accountState) { mutableStateOf(AiGate.mode(context)) }
    var phoneAssistant by remember { mutableStateOf(FtwVoiceInteractionService.isActive(context)) }
    var asksToday by remember { mutableStateOf<Int?>(null) }
    var memoryCount by remember { mutableStateOf<Int?>(null) }
    var defaultModel by remember { mutableStateOf(prefs.chatGptModel) }
    var defaultThinking by remember { mutableStateOf(prefs.chatGptReasoningEffort) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        mode = AiGate.mode(context)
        phoneAssistant = FtwVoiceInteractionService.isActive(context)
        scope.launch { asksToday = AiLog.countToday(context) }
        onRefreshUsage()
        scope.launch { memoryCount = runCatching { MemoryRepository(context).all().size }.getOrNull() }
    }
    var editName by remember { mutableStateOf(false) }
    var editCustom by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmDeleteChats by remember { mutableStateOf<Int?>(null) }
    // Chat, the bot and the assistant need the cloud: only with AI fully on.
    val enabled = mode == AiMode.ON
    val ready = enabled && state.accountState == ChatGptAccountState.READY

    SettingsPage(title = "AI", onBack = onBack) {
        SettingsCard {
            Column(Modifier.padding(8.dp)) {
                AiMode.entries.forEach { option ->
                    OptionLine(option.label, option == mode) {
                        AiGate.setMode(context, option)
                        mode = option
                        onRefresh()
                    }
                }
            }
        }

        if (mode != AiMode.OFF) {
            SettingsCard {
                if (enabled) {
                    if (ready) {
                        // Who is signed in and on which plan (C35).
                        NavRow(
                            "Account",
                            value = state.accountLabel ?: "Connected",
                            subtitle = planName(state.planLabel),
                            onClick = onOpenChat,
                        )
                    } else {
                        ActionRow("Account", "Connect", onClick = onOpenChat)
                    }
                }
                NavRow("Model") { onOpen(SettingsPane.AI_MODEL) }
                if (enabled) NavRow("Set up FTW by describing") { onOpen(SettingsPane.AI_SETUP) }
                NavRow("Usage", value = usageLine(asksToday, state)) { onOpen(SettingsPane.AI_USAGE) }
                NavRow("What AI can use") { onOpen(SettingsPane.AI_SCOPES) }
                NavRow("Activity") { onOpen(SettingsPane.AI_ACTIVITY) }
                NavRow("Scheduled") { onOpen(SettingsPane.AI_SCHEDULED) }
                NavRow("Errands") { onOpen(SettingsPane.AI_ERRANDS) }
                NavRow("How you write") { onOpen(SettingsPane.AI_WRITING) }
            }
            SettingsCard {
                // Android lets only the person pick the assistant, in its own settings.
                NavRow("Phone assistant", value = if (phoneAssistant) "FTW" else "Not FTW") {
                    context.startActivity(SettingsPages.intent(context, requireNotNull(SettingsPages.find("assistant"))))
                }
                NavRow("Languages", value = languagesSummary(VoiceSettings(context).config)) { onOpen(SettingsPane.AI_LANGUAGES) }
                // Off: before unlock FTW only asks to unlock (N57).
                var lockScreen by remember { mutableStateOf(VoiceSettings(context).config.answerOnLockScreen) }
                SwitchRow("Answer on lock screen", checked = lockScreen) { on ->
                    VoiceSettings(context).update { it.copy(answerOnLockScreen = on) }
                    lockScreen = on
                }
            }
        }

        if (ready) {
            // The default for new chats, always from Prefs, never the open chat's own model (C11).
            SettingsCard(label = "New chats") {
                val models = state.availableModels
                ChoiceRow(
                    title = "Default model",
                    options = models.map { it.label },
                    selected = models.indexOfFirst { it.id == defaultModel },
                    onSelect = {
                        onSelectDefaultModel(models[it].id)
                        defaultModel = prefs.chatGptModel
                        defaultThinking = prefs.chatGptReasoningEffort
                    },
                )
                val efforts = models.firstOrNull { it.id == defaultModel }?.reasoningEfforts
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOf("low", "medium", "high")
                ChoiceRow(
                    title = "Default thinking",
                    options = efforts.map(::reasoningLabel),
                    selected = efforts.indexOf(defaultThinking),
                    onSelect = {
                        onSelectDefaultReasoning(efforts[it])
                        defaultThinking = prefs.chatGptReasoningEffort
                    },
                )
            }
        }

        if (enabled) {
            // On means chat shows an approval card first; "Always allow" on that card turns it off (C40).
            SettingsCard(label = "Ask before") {
                AiTrust.entries.forEach { trust ->
                    var asks by remember(trust) { mutableStateOf(trust !in AiTrust.trusted(context)) }
                    SwitchRow(trust.label, checked = asks) { on ->
                        AiTrust.set(context, trust, allowed = !on)
                        asks = on
                    }
                }
            }
            val preset = state.persona.preset
            val presets = ChatGptPersonaPreset.settingsChoices
            SettingsCard(label = "Your bot") {
                ValueRow("Name", state.persona.botName) { editName = true }
                ChoiceRow(
                    title = "Voice",
                    subtitle = "Applies to new chats",
                    options = presets.map { it.label },
                    selected = presets.indexOf(preset),
                    onSelect = {
                        prefs.chatGptPersonaPreset = presets[it].id
                        prefs.chatGptPersonaOnboardingDone = true
                        onRefresh()
                        if (presets[it] == ChatGptPersonaPreset.CUSTOM) editCustom = true
                    },
                )
                if (preset == ChatGptPersonaPreset.CUSTOM) {
                    ValueRow("Your words", state.persona.customInstructions.ifBlank { "Not set" }) { editCustom = true }
                }
                NavRow("Memory", value = memoryCount?.toString()) { onOpen(SettingsPane.AI_MEMORY) }
                if (ready) NavRow("Meet your bot", value = "Run again", onClick = onMeetYourBot)
            }
        }

        LifeAiRows(prefs)

        if (mode != AiMode.OFF) {
            SettingsCard {
                SettingsItem("Delete all chats", titleColor = DangerColor, onClick = {
                    scope.launch { confirmDeleteChats = savedChatCount() }
                })
                if (ready) SettingsItem("Sign out", titleColor = DangerColor, onClick = { confirmSignOut = true })
            }
        }
    }

    if (editName) {
        EditValueSheet(
            title = "Bot name",
            initial = state.persona.botName,
            hint = "Ponshi",
            onDismiss = { editName = false },
            onSave = {
                prefs.chatGptBotName = it.take(ChatGptPersona.MAX_BOT_NAME_LENGTH)
                prefs.chatGptPersonaOnboardingDone = true
                editName = false
                onRefresh()
            },
        )
    }
    if (editCustom) {
        EditValueSheet(
            title = "How should it talk?",
            initial = state.persona.customInstructions,
            hint = "like my sarcastic flatmate who's into F1",
            onDismiss = { editCustom = false },
            onSave = {
                prefs.chatGptCustomPersona = it.take(ChatGptPersona.MAX_CUSTOM_LENGTH)
                prefs.chatGptPersonaOnboardingDone = true
                editCustom = false
                onRefresh()
            },
        )
    }
    confirmDeleteChats?.let { count ->
        FtwSheet(onDismiss = { confirmDeleteChats = null }, title = "Delete all chats?") {
            SheetText(
                when (count) {
                    0 -> "No chats saved on this phone."
                    1 -> "Deletes 1 chat from this phone. This can't be undone."
                    else -> "Deletes $count chats from this phone. This can't be undone."
                },
            )
            if (count > 0) {
                SolidButton("Delete all chats", modifier = Modifier.padding(top = 12.dp)) {
                    confirmDeleteChats = null
                    onDeleteAllChats()
                }
            }
        }
    }
    if (confirmSignOut) {
        FtwSheet(onDismiss = { confirmSignOut = false }, title = "Sign out?") {
            SheetText("AI turns off until you connect again. Your chats stay on this phone.")
            SolidButton("Sign out", modifier = Modifier.padding(top = 12.dp)) {
                confirmSignOut = false
                // Leaving AI on with no account would make every AI surface
                // offer itself and then fail.
                AiGate.setMode(context, AiMode.OFF)
                mode = AiMode.OFF
                onSignOut()
            }
        }
    }
}

@Composable
internal fun PlanUsageCard(state: ChatGptUiState) {
    val limits = listOfNotNull(
        state.usageRemainingPercent?.let { Triple(it, state.usageWindowLabel ?: "Usage", state.usageResetsAtMs) },
        state.secondaryUsageRemainingPercent?.let {
            Triple(it, state.secondaryUsageWindowLabel ?: "Weekly", state.secondaryUsageResetsAtMs)
        },
    )
    val is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    SettingsCard(label = "Plan left") {
        if (limits.isEmpty()) {
            ValueRow("Usage", "Not available")
        }
        limits.forEach { (percent, label, resetsAt) ->
            val left = percent.coerceIn(0, 100)
            Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    FtwText(label, style = rowStyle(), modifier = Modifier.weight(1f))
                    FtwText("$left%", style = rowStyle(), color = dimColor())
                }
                Spacer(Modifier.height(10.dp))
                ProgressBar(left / 100f, height = 6.dp)
                resetsAt?.takeIf { it > System.currentTimeMillis() }?.let {
                    Spacer(Modifier.height(6.dp))
                    FtwText(
                        "Resets ${resetTimeLabel(it, is24Hour = is24Hour)}",
                        style = FtwTheme.typography.textSmall,
                        color = dimColor(),
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** "Today 23 asks · 40% of plan used", the plan part only when the account reports it. */
/** "plus" from the account is shown as "Plus"; unknown or blank shows nothing. */
internal fun planName(plan: String?): String? =
    plan?.trim()?.takeIf(String::isNotEmpty)?.replace('_', ' ')?.replaceFirstChar(Char::uppercase)

private fun usageLine(asks: Int?, state: ChatGptUiState): String? {
    if (asks == null) return null
    val today = "Today $asks ${if (asks == 1) "ask" else "asks"}"
    val used = state.usageRemainingPercent?.let { 100 - it.coerceIn(0, 100) } ?: return today
    return "$today · $used% of plan used"
}

private fun reasoningLabel(value: String): String = when (value) {
    "none" -> "None"
    "minimal" -> "Minimal"
    "xhigh" -> "Extra high"
    else -> value.replaceFirstChar(Char::uppercase)
}
