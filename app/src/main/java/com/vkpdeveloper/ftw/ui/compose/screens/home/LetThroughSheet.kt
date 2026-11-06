package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.notifications.LetThrough
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * After deep mode: what was let through (N35), so one tap on Not important
 * keeps that app and chat out next time.
 */
@Composable
fun LetThroughSheet(items: List<LetThrough.Seen>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(items) }
    val muted = FtwTheme.colors.primary.copy(alpha = 0.5f)
    FtwSheet(onDismiss = onDismiss, title = "Deep mode ended") {
        FtwText("Let through: ${items.size}", style = FtwTheme.typography.textSmall, color = muted, modifier = Modifier.padding(horizontal = 24.dp))
        shown.forEach { seen ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    FtwText(seen.title, style = FtwTheme.typography.textSmallBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FtwText(seen.text, style = FtwTheme.typography.textSmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                GhostButton("Not important") {
                    LetThrough.notImportant(context, seen)
                    shown = shown - seen
                }
            }
        }
        SolidButton("Done", modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), onClick = onDismiss)
    }
}
