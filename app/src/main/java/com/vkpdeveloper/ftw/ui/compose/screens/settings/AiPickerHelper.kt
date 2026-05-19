package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Context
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.vkpdeveloper.ftw.ai.AiApp
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun AiPickerDialog(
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
            AiAppDetector.installedAiApps.forEach { app ->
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

fun launchAiAppFromSettings(context: Context, app: AiApp, uri: Uri) {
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
}
