package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.ai.AiBlockedException
import com.vkpdeveloper.ftw.ai.AiReceipts
import com.vkpdeveloper.ftw.ai.AiSetup
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

/** Settings > AI > Set up by describing (N76): proposed changes as rows to tick, then Apply. */
@Composable
fun AiSetupPage(viewModel: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps = rememberAppList(viewModel)
    var description by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var proposals by remember { mutableStateOf<List<AiSetup.Change>?>(null) }
    var picked by remember { mutableStateOf<Set<AiSetup.Change>>(emptySet()) }

    SettingsPage(title = "Tell FTW how you use your phone", onBack = onBack) {
        val style = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary)
        BasicTextField(
            value = description,
            onValueChange = { description = it },
            textStyle = style,
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(cardColor())
                .padding(16.dp),
            decorationBox = { inner ->
                Box {
                    if (description.isEmpty()) {
                        FtwText(text = "I want less Instagram, I work 9 to 6, I use WhatsApp, Maps and Spotify most", style = style, color = dimColor())
                    }
                    inner()
                }
            },
        )
        SolidButton(
            if (busy) "Thinking..." else "Suggest",
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            enabled = !busy && description.isNotBlank() && apps != null,
        ) {
            busy = true
            problem = null
            scope.launch {
                runCatching { AiSetup.propose(context, description.trim(), apps.orEmpty(), isAccessServiceEnabled(context)) }
                    .onSuccess {
                        proposals = it
                        picked = it.toSet()
                    }
                    .onFailure {
                        proposals = null
                        problem = when (it) {
                            is AiBlockedException -> it.message
                            is TimeoutCancellationException -> "That took too long. Try again."
                            else -> it.message
                        } ?: "Couldn't get suggestions."
                    }
                busy = false
            }
        }
        problem?.let { SettingsCard { ValueRow(it, "") } }
        val shown = proposals ?: return@SettingsPage
        if (shown.isEmpty()) {
            SettingsCard { ValueRow("Nothing to change", "") }
            return@SettingsPage
        }
        SettingsCard(label = "Suggested") {
            shown.forEach { change ->
                SwitchRow(change.line, checked = change in picked) { on -> picked = if (on) picked + change else picked - change }
            }
        }
        SolidButton("Apply", modifier = Modifier.fillMaxWidth().padding(top = 12.dp), enabled = picked.isNotEmpty() && !busy) {
            busy = true
            scope.launch {
                runCatching { AiSetup.apply(context, shown.filter { it in picked }) }
                    .onSuccess {
                        AiReceipts.toast(context, it)
                        onBack()
                    }
                    .onFailure { problem = it.message ?: "Couldn't apply that." }
                busy = false
            }
        }
    }
}
