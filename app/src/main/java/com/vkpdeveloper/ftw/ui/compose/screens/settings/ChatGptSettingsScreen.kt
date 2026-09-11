package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.assistant.AssistantActivity
import com.vkpdeveloper.ftw.assistant.AssistantOverlayService
import com.vkpdeveloper.ftw.assistant.wake.WakeWordModels
import com.vkpdeveloper.ftw.assistant.wake.WakeWordService
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import kotlinx.coroutines.launch
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun ChatGptSettingsScreen(
    prefs: Prefs,
    state: ChatGptUiState,
    onOpenChat: () -> Unit,
    onMeetYourBot: () -> Unit,
    onRefresh: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectReasoning: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    var expanded by remember { mutableStateOf(true) }
    var enabled by remember { mutableStateOf(prefs.chatGptEnabled) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var assistantEnabled by remember { mutableStateOf(prefs.assistantEnabled) }
    var wakeWordEnabled by remember { mutableStateOf(prefs.assistantWakeWordEnabled) }
    var wakeWordStatus by remember { mutableStateOf("") }
    var defaultLauncher by remember { mutableStateOf(context.isDefaultLauncher()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                assistantEnabled = prefs.assistantEnabled
                wakeWordEnabled = prefs.assistantWakeWordEnabled
                defaultLauncher = context.isDefaultLauncher()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var showModelSelector by remember { mutableStateOf(false) }
    var showReasoningSelector by remember { mutableStateOf(false) }
    var showPersonaSelector by remember { mutableStateOf(false) }
    var showBotNameEditor by remember { mutableStateOf(false) }
    var botName by remember { mutableStateOf(prefs.chatGptBotName) }
    var customPersona by remember { mutableStateOf(prefs.chatGptCustomPersona) }
    // Models are downloaded rather than bundled, so enabling can take a moment and can
    // fail. The row's value carries that state; there is no separate progress UI. The
    // setting only turns on once the models are on disk, so "On" always means usable.
    fun enableWakeWord() {
        scope.launch {
            if (!WakeWordModels.ready(context)) {
                wakeWordStatus = "Downloading models"
                val result = WakeWordModels.download(context) { percent ->
                    wakeWordStatus = "Downloading models $percent%"
                }
                if (result.isFailure) {
                    wakeWordStatus = "Download failed"
                    return@launch
                }
            }
            wakeWordStatus = ""
            wakeWordEnabled = true
            prefs.assistantWakeWordEnabled = true
            runCatching { AppConfigStore.snapshotNow(context) }
            WakeWordService.sync(context)
        }
    }

    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) enableWakeWord() else wakeWordStatus = "Microphone access needed"
    }

    // Signing out drops stored credentials, so it asks once rather than
    // acting on the tap that lands next to "Account".
    var confirmSignOut by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        HiddenSubScreenTitleSpace("AI")

        AccordionSection(
            title = "AI",
            expanded = expanded,
            onToggle = { expanded = !expanded },
        ) {
            SettingsRow(
                label = "Assistant over apps",
                value = when {
                    !defaultLauncher -> "Requires default launcher"
                    assistantEnabled -> "On"
                    else -> "Off"
                },
                onClick = {
                    if (defaultLauncher && prefs.assistantEnabled) {
                        prefs.assistantEnabled = false
                        assistantEnabled = false
                        AssistantOverlayService.sync(context)
                        scope.launch { runCatching { AppConfigStore.snapshotNow(context) } }
                    } else context.startActivity(AssistantActivity.intent(context, enable = true))
                },
            )
            SettingsRow(
                label = "Wake word",
                value = when {
                    !assistantEnabled -> "Requires assistant"
                    wakeWordStatus.isNotBlank() -> wakeWordStatus
                    wakeWordEnabled -> "On"
                    else -> "Off"
                },
                onClick = onClick@{
                    if (!assistantEnabled) return@onClick
                    if (wakeWordEnabled) {
                        wakeWordEnabled = false
                        wakeWordStatus = ""
                        prefs.assistantWakeWordEnabled = false
                        WakeWordService.stop(context)
                        scope.launch { runCatching { AppConfigStore.snapshotNow(context) } }
                        return@onClick
                    }
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) enableWakeWord()
                    else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                },
            )
            if (state.accountState == ChatGptAccountState.READY) {
                UsageRemaining(
                    remainingPercent = state.usageRemainingPercent,
                    label = state.usageWindowLabel,
                    secondaryRemainingPercent = state.secondaryUsageRemainingPercent,
                    secondaryLabel = state.secondaryUsageWindowLabel,
                )
                Spacer(Modifier.height(12.dp))
            }

            SettingsRow(
                label = "Integration",
                value = if (enabled) "On" else "Off",
                onClick = {
                    enabled = !enabled
                    prefs.chatGptEnabled = enabled
                    if (!enabled) {
                        prefs.assistantEnabled = false
                        assistantEnabled = false
                        AssistantOverlayService.sync(context)
                    }
                    showModelSelector = false
                    showReasoningSelector = false
                    onRefresh()
                },
            )

            SettingsRow(
                label = "Account",
                value = when {
                    !enabled -> "Enable first"
                    state.accountState == ChatGptAccountState.READY -> "Connected"
                    else -> "Connect"
                },
                onClick = onOpenChat.takeIf { enabled },
            )

            SettingsRow(
                label = "Model",
                value = if (state.accountState == ChatGptAccountState.READY) state.modelLabel else "Connect first",
                onClick = {
                    if (enabled && state.availableModels.isNotEmpty()) {
                        showModelSelector = !showModelSelector
                        showReasoningSelector = false
                    }
                },
            )
            if (showModelSelector) {
                state.availableModels.chunked(2).forEach { row ->
                    OptionSelector(
                        options = row.map { it.label },
                        onSelect = { index ->
                            onSelectModel(row[index].id)
                            showModelSelector = false
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }

            SettingsRow(
                label = "Reasoning",
                value = reasoningLabel(state.reasoningEffort),
                onClick = {
                    if (enabled) {
                        showReasoningSelector = !showReasoningSelector
                        showModelSelector = false
                    }
                },
            )
            if (showReasoningSelector) {
                val values = state.availableReasoningEfforts
                val labels = values.map(::reasoningLabel)
                OptionSelector(
                    options = labels,
                    onSelect = { index ->
                        onSelectReasoning(values[index])
                        showReasoningSelector = false
                    },
                )
            }

            SettingsRow(
                label = "Bot name",
                value = prefs.chatGptBotName,
                onClick = { showBotNameEditor = !showBotNameEditor },
            )
            if (showBotNameEditor) {
                CompactTextEditor(
                    value = botName,
                    placeholder = "Ponshi",
                    onValueChange = { botName = it.take(ChatGptPersona.MAX_BOT_NAME_LENGTH) },
                    onSave = {
                        prefs.chatGptBotName = botName
                        prefs.chatGptPersonaOnboardingDone = true
                        showBotNameEditor = false
                        onRefresh()
                    },
                )
            }

            val selectedPersona = ChatGptPersonaPreset.fromId(prefs.chatGptPersonaPreset)
            SettingsRow(
                label = "Voice",
                value = selectedPersona.label,
                onClick = { showPersonaSelector = !showPersonaSelector },
            )
            if (showPersonaSelector) {
                ChatGptPersonaPreset.settingsChoices.chunked(2).forEach { row ->
                    OptionSelector(
                        options = row.map { it.label },
                        onSelect = { index ->
                            val selected = row[index]
                            prefs.chatGptPersonaPreset = selected.id
                            prefs.chatGptPersonaOnboardingDone = true
                            showPersonaSelector = selected == ChatGptPersonaPreset.CUSTOM
                            onRefresh()
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
            if (selectedPersona == ChatGptPersonaPreset.CUSTOM) {
                CompactTextEditor(
                    value = customPersona,
                    placeholder = "talk like my sarcastic flatmate who's into F1",
                    onValueChange = { customPersona = it.take(ChatGptPersona.MAX_CUSTOM_LENGTH) },
                    onSave = {
                        prefs.chatGptCustomPersona = customPersona
                        prefs.chatGptPersonaOnboardingDone = true
                        onRefresh()
                    },
                )
            }

            SettingsRow(
                label = "Meet your bot",
                value = "Run again",
                onClick = onMeetYourBot.takeIf { state.accountState == ChatGptAccountState.READY },
            )
            FtwText(
                text = "Voice changes apply to new chats.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 6.dp),
            )

            // Only offered once there is a session to end.
            if (state.accountState == ChatGptAccountState.READY) {
                SettingsRow(
                    label = "Sign out",
                    value = if (confirmSignOut) "Tap to confirm" else "",
                    onClick = {
                        if (confirmSignOut) {
                            confirmSignOut = false
                            showModelSelector = false
                            showReasoningSelector = false
                            // Signing out turns the integration off too. Leaving
                            // it "On" with no account reads as still working, and
                            // every AI-backed surface would keep offering
                            // itself only to fail at the point of use.
                            enabled = false
                            prefs.chatGptEnabled = false
                            onSignOut()
                            onRefresh()
                        } else {
                            confirmSignOut = true
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(64.dp))
    }
}

@Composable
private fun CompactTextEditor(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp, max = 112.dp),
            textStyle = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary),
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            decorationBox = { inner ->
                Box {
                    if (value.isBlank()) {
                        FtwText(
                            text = placeholder,
                            style = FtwTheme.typography.textSmall,
                            color = FtwTheme.colors.primaryTrans50,
                        )
                    }
                    inner()
                }
            },
        )
        FtwText(
            text = "Save",
            style = FtwTheme.typography.textSmallBold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(FtwTheme.colors.primaryShade)
                .clickable(onClick = onSave)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

private fun reasoningLabel(value: String): String = when (value) {
    "none" -> "None"
    "minimal" -> "Minimal"
    "xhigh" -> "Extra high"
    else -> value.replaceFirstChar(Char::uppercase)
}

@Composable
private fun UsageRemaining(
    remainingPercent: Int?,
    label: String?,
    secondaryRemainingPercent: Int?,
    secondaryLabel: String?,
) {
    val remaining = remainingPercent?.coerceIn(0, 100)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        FtwText(
            text = remaining?.let { "$it% left" } ?: "Usage unavailable",
            style = FtwTheme.typography.textMedium,
        )
        label?.let {
            Spacer(Modifier.height(2.dp))
            FtwText(text = it, style = FtwTheme.typography.textSmall)
        }
        Spacer(Modifier.height(8.dp))
        RemainingBar(remaining)
        secondaryRemainingPercent?.coerceIn(0, 100)?.let { secondary ->
            Spacer(Modifier.height(12.dp))
            FtwText(
                text = "$secondary% left · ${secondaryLabel ?: "Secondary limit"}",
                style = FtwTheme.typography.textSmallBold,
            )
            Spacer(Modifier.height(7.dp))
            RemainingBar(secondary)
        }
    }
}

@Composable
private fun RemainingBar(remaining: Int?) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(7.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(FtwTheme.colors.primaryShade),
    ) {
        if (remaining != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(remaining / 100f)
                    .height(7.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(FtwTheme.colors.primary),
            )
        }
    }
}
