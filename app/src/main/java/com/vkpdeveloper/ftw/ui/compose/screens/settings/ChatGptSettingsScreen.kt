package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun ChatGptSettingsScreen(
    prefs: Prefs,
    state: ChatGptUiState,
    onOpenChat: () -> Unit,
    onRefresh: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectReasoning: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    var expanded by remember { mutableStateOf(true) }
    var enabled by remember { mutableStateOf(prefs.chatGptEnabled) }
    var showModelSelector by remember { mutableStateOf(false) }
    var showReasoningSelector by remember { mutableStateOf(false) }
    // Signing out drops stored credentials, so it asks once rather than
    // acting on the tap that lands next to "Account".
    var confirmSignOut by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        HiddenSubScreenTitleSpace("ChatGPT")

        AccordionSection(
            title = "ChatGPT",
            expanded = expanded,
            onToggle = { expanded = !expanded },
        ) {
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
                            // every ChatGPT-backed surface would keep offering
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
