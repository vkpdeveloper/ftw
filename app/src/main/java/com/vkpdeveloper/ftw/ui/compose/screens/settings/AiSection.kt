package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

private data class AiFile(val label: String, val path: List<String>)

private val AI_FILES = listOf(
    AiFile("Habits", listOf("habit.json")),
    AiFile("Budget", listOf("finance", "budget.json")),
    AiFile("Deep Work", listOf("deep-work.json")),
)

@OptIn(ExperimentalLayoutApi::class)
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
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AI_FILES.forEach { aiFile ->
                FtwText(
                    text = aiFile.label,
                    style = FtwTheme.typography.textSmall,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(FtwTheme.colors.primaryShadeDark)
                        .clickable {
                            val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                            if (rootUri == null) { context.showToast("Set root first"); return@clickable }
                            val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri))
                            var doc = root
                            for (segment in aiFile.path) { doc = doc?.findFile(segment) }
                            if (doc == null) { context.showToast("${aiFile.path.last()} not found"); return@clickable }
                            val apps = AiAppDetector.installedAiApps
                            if (apps.size == 1) {
                                launchAiAppFromSettings(context, apps.first(), doc.uri)
                            } else {
                                pendingUri = doc.uri
                                showAppPicker = true
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (showAppPicker && pendingUri != null) {
        AiPickerDialog(
            onPick = { app ->
                showAppPicker = false
                launchAiAppFromSettings(context, app, pendingUri!!)
                pendingUri = null
            },
            onDismiss = {
                showAppPicker = false
                pendingUri = null
            },
        )
    }
}
