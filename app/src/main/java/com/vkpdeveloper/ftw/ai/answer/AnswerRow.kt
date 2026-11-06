package com.vkpdeveloper.ftw.ai.answer

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.helper.openUrl
import com.vkpdeveloper.ftw.ui.compose.screens.settings.PillButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * The answer row above the drawer's matches: a muted "Answer" label, the
 * answer in up to three lines, its sources as plain domains. Tap shows all of
 * it with Copy and Continue in chat.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnswerRow(answer: DrawerAnswer, onContinue: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var expanded by rememberSaveable(answer.query) { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = answer.done) { expanded = !expanded }
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .animateContentSize()
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        FtwText(
            text = "Answer",
            style = FtwTheme.typography.textSmall,
            alpha = 0.5f,
        )
        FtwText(
            text = answer.text.ifBlank { "..." },
            style = FtwTheme.typography.textSmall,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (answer.sources.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 6.dp)) {
                answer.sources.forEach { url ->
                    FtwText(
                        text = QuickAi.domain(url),
                        style = FtwTheme.typography.textSmall.copy(textDecoration = TextDecoration.Underline),
                        alpha = 0.6f,
                        maxLines = 1,
                        modifier = Modifier.clickable { context.openUrl(url) },
                    )
                }
            }
        }
        val page = answer.settingsPage
        if (answer.done && (expanded || page != null || answer.apps.isNotEmpty())) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                if (page != null) PillButton("Open ${page.label}") {
                    context.startActivity(SettingsPages.intent(context, page))
                }
                answer.apps.forEach { pick ->
                    PillButton(pick.label) {
                        context.packageManager.getLaunchIntentForPackage(pick.pkg)?.let(context::startActivity)
                    }
                }
                if (expanded) {
                    PillButton("Copy") {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("FTW", answer.text))
                    }
                    PillButton("Continue in chat") { onContinue(answer.query) }
                }
            }
        }
    }
}
