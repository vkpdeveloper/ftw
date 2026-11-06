package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.AiLog
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ui.compose.screens.settings.EditValueSheet
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.OptionLine
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsItem
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import kotlinx.coroutines.launch

/**
 * Long-press menu for any AI answer (A09): Copy and Report answer. Any surface
 * that shows an answer can use it; reports stay on this phone.
 */
@Composable
fun AiAnswerMenu(
    surface: AiSurface,
    question: String,
    answer: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    var reporting by remember { mutableStateOf(false) }
    if (reporting) {
        ReportAnswerSheet(surface, question, answer, onDone = onDismiss)
        return
    }
    FtwSheet(onDismiss = onDismiss) {
        SettingsItem("Copy", onClick = {
            onCopy()
            onDismiss()
        })
        SettingsItem("Report answer", onClick = { reporting = true })
    }
}

private val REASONS = listOf("Wrong", "Offensive", "Other")

/** Reason, optional note, saved to the AI log. Chat opens it from its own message sheet. */
@Composable
fun ReportAnswerSheet(surface: AiSurface, question: String, answer: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    var editNote by remember { mutableStateOf(false) }
    if (editNote) {
        EditValueSheet(
            title = "Note (optional)",
            initial = note,
            hint = "What was wrong?",
            onDismiss = { editNote = false },
            onSave = {
                note = it.take(500)
                editNote = false
            },
        )
        return
    }
    FtwSheet(onDismiss = onDone, title = "Report answer") {
        Column {
            REASONS.forEach { option -> OptionLine(option, option == reason) { reason = option } }
            Spacer(Modifier.height(8.dp))
            GhostButton(note.ifBlank { "Note (optional)" }) { editNote = true }
        }
        SolidButton("Send report", modifier = Modifier.padding(top = 12.dp), enabled = reason != null) {
            val chosen = reason ?: return@SolidButton
            scope.launch {
                AiLog.report(context, surface, chosen, note, question, answer)
                FtwToast.show(context, ToastMessage("Thanks. Report saved."))
                onDone()
            }
        }
    }
}
