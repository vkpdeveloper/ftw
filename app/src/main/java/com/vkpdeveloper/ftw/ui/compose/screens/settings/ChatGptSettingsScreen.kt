package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import com.vkpdeveloper.ftw.helper.showToast
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import com.vkpdeveloper.ftw.chatgpt.humanizeModelId
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.assistant.PhoneAssistant
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.chatgpt.AnswerDepth
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.chatgpt.resetTimeLabel
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import androidx.compose.ui.text.style.TextAlign
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText

@Composable
fun AiPage(
    prefs: Prefs,
    state: ChatGptUiState,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onMeetYourBot: () -> Unit,
    onRefresh: () -> Unit,
    onSelectDefaultReasoning: (String) -> Unit,
    onSignOut: () -> Unit,
    onOpenScopes: () -> Unit,
    onOpenAdvanced: () -> Unit,
) {
    val context = LocalContext.current
    var mode by remember(state.accountState) { mutableStateOf(prefs.aiMode) }
    var defaultThinking by remember { mutableStateOf(prefs.chatGptReasoningEffort) }
    var phoneAssistant by remember { mutableStateOf(PhoneAssistant.isFtw(context)) }
    var speakAnswers by remember { mutableStateOf(prefs.assistantSpeakAnswers) }
    var waitingForMic by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        mode = prefs.aiMode
        phoneAssistant = PhoneAssistant.isFtw(context)
        // Back from Android's microphone question: go on to the phone's picker if it was allowed.
        if (waitingForMic && PermissionStatus.isGranted(context, prefs, Capability.MICROPHONE)) PhoneAssistant.openSettings(context)
        waitingForMic = false
    }
    var editName by remember { mutableStateOf(false) }
    var editCustom by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    // Chat and the bot need the cloud model, so only with AI fully on.
    val enabled = mode == AiMode.ON
    val ready = enabled && state.accountState == ChatGptAccountState.READY
    val name = state.persona.botName

    SettingsPage(title = name, onBack = onBack) {
        SettingsCard {
            Column(Modifier.padding(8.dp)) {
                AiMode.entries.forEach { option ->
                    OptionLine(option.label, option == mode, sub = option.hint) {
                        // Capture is hidden behind a hold on Search: say so the first time AI goes on.
                        if (mode == AiMode.OFF && option != AiMode.OFF && !prefs.captureTipShown) {
                            prefs.captureTipShown = true
                            context.showToast("Tip: hold Search to capture a task or spend")
                        }
                        AiGate.setMode(context, option)
                        mode = option
                        // Off takes ftw out of the assistant list, and Android drops it a moment later.
                        if (option == AiMode.OFF) phoneAssistant = false
                        onRefresh()
                    }
                }
            }
        }

        if (enabled) {
            SettingsCard {
                if (ready) {
                    // The account is shown, not opened; the chat has its own row.
                    ValueRow("Account", "Connected", subtitle = state.accountLabel)
                    NavRow("Open chat", onClick = onOpenChat)
                } else {
                    ActionRow("Account", "Connect", subtitle = "Your ChatGPT account", onClick = onOpenChat)
                }
            }
        }

        if (ready) UsageCard(state)

        // Timers, calls and apps need no AI account, so this stays with AI on this phone only (A32).
        if (mode != AiMode.OFF) SettingsCard(label = "Assistant") {
            if (phoneAssistant) {
                NavRow("Phone assistant", value = "CalmOS") { PhoneAssistant.openSettings(context) }
            } else {
                CapabilityEnabler(prefs, onNotNow = { waitingForMic = false }) { enable ->
                    ActionRow("Phone assistant", "Set up") {
                        // Android then sends other apps' voice typing through CalmOS too, which fails without the microphone.
                        if (PermissionStatus.isGranted(context, prefs, Capability.MICROPHONE)) {
                            PhoneAssistant.openSettings(context)
                        } else {
                            waitingForMic = true
                            enable(Capability.MICROPHONE, "To hear you, and to keep voice typing working in your other apps.")
                        }
                    }
                }
            }
            SwitchRow("Speak answers", speakAnswers) {
                prefs.assistantSpeakAnswers = it
                speakAnswers = it
            }
        }

        if (mode != AiMode.OFF) {
            SettingsCard { NavRow("What $name can use", onClick = onOpenScopes) }
        }

        if (ready) {
            // The default for new chats, always from Prefs, never the open chat's own model (C11).
            SettingsCard(label = "New chats") {
                val efforts = defaultEfforts(state, prefs.chatGptModel)
                val depths = AnswerDepth.entries
                ChoiceRow(
                    title = "Answers",
                    subtitle = "Thorough thinks longer before it answers",
                    options = depths.map { it.label },
                    selected = AnswerDepth.of(defaultThinking).ordinal,
                    onSelect = {
                        onSelectDefaultReasoning(depths[it].effortFor(efforts))
                        defaultThinking = prefs.chatGptReasoningEffort
                    },
                )
                NavRow("Advanced", onClick = onOpenAdvanced)
            }
        }

        if (enabled) {
            val preset = state.persona.preset
            val presets = ChatGptPersonaPreset.settingsChoices
            SettingsCard(label = "$name's personality") {
                ValueRow("Name", name) { editName = true }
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
                if (ready) NavRow("Meet $name", value = "Run again", onClick = onMeetYourBot)
            }
        }

        if (ready) {
            SettingsCard {
                SettingsItem("Sign out", titleColor = DangerColor, onClick = { confirmSignOut = true })
            }
        }
    }

    if (editName) {
        EditValueSheet(
            title = "Rename $name",
            initial = name,
            hint = ChatGptPersona.DEFAULT_BOT_NAME,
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
    if (confirmSignOut) {
        FtwSheet(onDismiss = { confirmSignOut = false }, title = "Sign out?") {
            SheetText("$name stays on this phone only until you connect again. Your chats stay on this phone.")
            SolidButton("Sign out", modifier = Modifier.padding(top = 12.dp)) {
                confirmSignOut = false
                // Leaving AI on with no account would make every AI surface
                // offer itself and then fail.
                AiGate.setMode(context, AiMode.LOCAL)
                mode = AiMode.LOCAL
                onSignOut()
            }
        }
    }
}

/** The default model's thinking levels, or the usual three when the model doesn't list its own. */
private fun defaultEfforts(state: ChatGptUiState, model: String): List<String> =
    state.availableModels.firstOrNull { it.id == model }?.reasoningEfforts
        ?.takeIf { it.isNotEmpty() }
        ?: listOf("low", "medium", "high")

/**
 * Settings > Ponshi > Advanced: the model and its raw thinking levels for
 * new chats, and which model the phone assistant uses.
 */
@Composable
fun AiAdvancedPage(
    prefs: Prefs,
    state: ChatGptUiState,
    onBack: () -> Unit,
    onSelectDefaultModel: (String) -> Unit,
    onSelectDefaultReasoning: (String) -> Unit,
) {
    var defaultModel by remember { mutableStateOf(prefs.chatGptModel) }
    var defaultThinking by remember { mutableStateOf(prefs.chatGptReasoningEffort) }
    var assistantModel by remember { mutableStateOf(prefs.assistantModel) }
    var pickAssistantModel by remember { mutableStateOf(false) }
    val ready = prefs.aiMode == AiMode.ON && state.accountState == ChatGptAccountState.READY

    SettingsPage(title = "Advanced", onBack = onBack) {
        if (ready) {
            SettingsCard(label = "New chats") {
                val models = state.availableModels
                ChoiceRow(
                    title = "Model",
                    options = models.map { it.label },
                    selected = models.indexOfFirst { it.id == defaultModel },
                    onSelect = {
                        onSelectDefaultModel(models[it].id)
                        defaultModel = prefs.chatGptModel
                        defaultThinking = prefs.chatGptReasoningEffort
                    },
                )
                val efforts = defaultEfforts(state, defaultModel)
                ChoiceRow(
                    title = "Thinking",
                    options = efforts.map(::reasoningLabel),
                    selected = efforts.indexOf(defaultThinking),
                    onSelect = {
                        onSelectDefaultReasoning(efforts[it])
                        defaultThinking = prefs.chatGptReasoningEffort
                    },
                )
            }
            SettingsCard(label = "Assistant") {
                NavRow("Assistant model", value = if (assistantModel == "chat") "Same as chat" else "Fast") {
                    pickAssistantModel = true
                }
            }
        } else {
            SettingsNote("Connect your AI account to choose a model.")
        }
    }

    if (pickAssistantModel) {
        val chatModel =
            state.availableModels.firstOrNull { it.id == defaultModel }?.label ?: humanizeModelId(defaultModel)
        FtwSheet(onDismiss = { pickAssistantModel = false }, title = "Assistant model") {
            listOf(
                Triple("fast", "Fast", "Quick one-line answers"),
                Triple("chat", "Same as chat", "$chatModel, Thinking: ${reasoningLabel(defaultThinking)}"),
            ).forEach { (id, title, subtitle) ->
                RadioRow(title, subtitle, selected = assistantModel == id) {
                    assistantModel = id
                    prefs.assistantModel = id
                }
            }
            SolidButton("Done", modifier = Modifier.padding(top = 16.dp)) { pickAssistantModel = false }
        }
    }
}

@Composable
private fun UsageCard(state: ChatGptUiState) {
    val limits = listOfNotNull(
        state.usageRemainingPercent?.let { Triple(it, state.usageWindowLabel ?: "Usage", state.usageResetsAtMs) },
        state.secondaryUsageRemainingPercent?.let {
            Triple(it, state.secondaryUsageWindowLabel ?: "Weekly", state.secondaryUsageResetsAtMs)
        },
    )
    val is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    SettingsCard(label = "Usage left") {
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

/** A sheet row with a hairline above and a radio circle on the right. */
@Composable
private fun RadioRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    val ink = FtwTheme.colors.primary
    Column(Modifier.drawBehind { drawLine(ink.copy(alpha = 0.12f), Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }) {
        Row(
            Modifier.fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                FtwText(title, style = rowStyle())
                Spacer(Modifier.height(2.dp))
                FtwText(subtitle, style = subStyle(), color = dimInk(0.45f, 0.7f))
            }
            Box(
                Modifier.padding(start = 12.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .then(
                        if (selected) Modifier.background(ink)
                        else Modifier.border(1.5.dp, dimInk(0.35f, 0.55f), CircleShape)
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Box(Modifier.size(8.dp).clip(CircleShape).background(FtwTheme.colors.primaryInverse))
            }
        }
    }
}

private fun reasoningLabel(value: String): String = when (value) {
    "none" -> "None"
    "minimal" -> "Minimal"
    "xhigh" -> "Extra high"
    else -> value.replaceFirstChar(Char::uppercase)
}
