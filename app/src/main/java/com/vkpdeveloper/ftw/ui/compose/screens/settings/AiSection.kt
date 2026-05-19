package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.ai.AiApp
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun AiSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
) {
    val context = LocalContext.current
    var showAppPicker by remember { mutableStateOf(false) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }

    AccordionSection(title = "AI", expanded = expanded, onToggle = onToggle) {
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                    if (rootUri == null) { context.showToast("Set root first"); return@clickable }
                    val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri))
                    val file = root?.findFile("habit.json")
                    if (file == null) { context.showToast("habit.json not found"); return@clickable }
                    pendingUri = file.uri
                    showAppPicker = true
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Habits", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Open in AI", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                    if (rootUri == null) { context.showToast("Set root first"); return@clickable }
                    val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri))
                    val file = root?.findFile("finance")?.findFile("budget.json")
                    if (file == null) { context.showToast("budget.json not found"); return@clickable }
                    pendingUri = file.uri
                    showAppPicker = true
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(text = "Budget", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = "Open in AI", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
    }

    if (showAppPicker && pendingUri != null) {
        AiAppPickerDialog(
            apps = AiAppDetector.installedAiApps,
            onPick = { app ->
                showAppPicker = false
                val uri = pendingUri!!
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage(app.packageName)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (app.packageName == "com.openai.chatgpt") {
                        putExtra(Intent.EXTRA_STREAM, uri)
                    } else {
                        val text = context.contentResolver.openInputStream(uri)
                            ?.bufferedReader()?.use { it.readText() } ?: ""
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                }
                context.startActivity(intent)
                pendingUri = null
            },
            onDismiss = {
                showAppPicker = false
                pendingUri = null
            },
        )
    }
}

@Composable
private fun AiAppPickerDialog(
    apps: List<AiApp>,
    onPick: (AiApp) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(FtwTheme.colors.primaryInverse, RoundedCornerShape(12.dp))
                .padding(16.dp)
        ) {
            FtwText(text = "Open with", style = FtwTheme.typography.textLarge, modifier = Modifier.padding(bottom = 12.dp))
            apps.forEach { app ->
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { onPick(app) }
                        .padding(vertical = 10.dp)
                ) {
                    FtwText(text = app.label, style = FtwTheme.typography.textSmall, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}
