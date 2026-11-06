package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryEntry
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.launch

/**
 * What the bot knows, in memory.md (N66, C05). Newest first; tap fixes an
 * answer, long-press forgets. Pause memory is the Memory switch in What AI
 * can use, so it lives in config.json with the other scopes.
 */
@Composable
fun MemoryPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memories = remember { MemoryRepository(context) }
    val settings = remember { AiSettings(context) }
    var paused by remember { mutableStateOf(AiScope.MEMORY !in settings.scopes) }
    var entries by remember { mutableStateOf<List<MemoryEntry>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryEntry?>(null) }
    var confirmForgetAll by remember { mutableStateOf(false) }
    LaunchedEffect(reload) { entries = runCatching { memories.all() }.getOrDefault(emptyList()) }

    fun change(done: String, block: suspend () -> Unit) {
        scope.launch {
            val ok = runCatching { block() }.isSuccess
            FtwToast.show(context, ToastMessage(if (ok) done else "Couldn't change memory"))
            reload++
        }
    }

    SettingsPage(title = "Memory", onBack = onBack) {
        SettingsCard {
            SwitchRow("Pause memory", paused) { on ->
                paused = on
                settings.scopes = if (on) settings.scopes - AiScope.MEMORY else settings.scopes + AiScope.MEMORY
            }
        }
        val all = entries ?: return@SettingsPage
        if (all.isEmpty()) {
            SettingsCard { SettingsItem("Nothing saved yet. Say \"remember...\" to the assistant.") }
            return@SettingsPage
        }
        SheetField(query, { query = it }, hint = "Search memory")
        val shown = memoryMatches(all, query)
        SettingsCard {
            if (shown.isEmpty()) SettingsItem("No match")
            shown.forEach { entry ->
                SettingsItem(
                    title = entry.question,
                    subtitle = entry.answer,
                    onClick = { editing = entry },
                    onLongClick = { change("Forgot ${entry.question}") { memories.forget(entry.key) } },
                )
            }
        }
        SettingsCard {
            SettingsItem("Forget everything", titleColor = DangerColor, onClick = { confirmForgetAll = true })
        }
    }

    editing?.let { entry ->
        EditValueSheet(
            title = entry.question,
            initial = entry.answer,
            hint = "Answer",
            onDismiss = { editing = null },
            onSave = { answer ->
                editing = null
                if (answer.isNotBlank() && answer != entry.answer) {
                    change("Saved") { memories.remember(entry.key, entry.question, answer) }
                }
            },
            extra = {
                // Red text, so it never reads as a second field.
                FtwText(
                    text = "Forget",
                    color = DangerColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            editing = null
                            change("Forgot ${entry.question}") { memories.forget(entry.key) }
                        }
                        .padding(vertical = 12.dp),
                )
            },
        )
    }
    if (confirmForgetAll) {
        FtwSheet(onDismiss = { confirmForgetAll = false }, title = "Forget everything?") {
            SheetText("Chats and the assistant stop knowing all ${entries?.size ?: 0} things. This can't be undone.")
            SolidButton("Forget everything", modifier = Modifier.padding(top = 12.dp)) {
                confirmForgetAll = false
                change("Memory cleared") { memories.forgetAll() }
            }
        }
    }
}

/** Rows whose question or answer contains every typed word. */
internal fun memoryMatches(entries: List<MemoryEntry>, query: String): List<MemoryEntry> {
    val words = query.lowercase().split(' ').filter(String::isNotBlank)
    return entries.filter { entry ->
        val text = "${entry.question} ${entry.answer}".lowercase()
        words.all(text::contains)
    }
}
