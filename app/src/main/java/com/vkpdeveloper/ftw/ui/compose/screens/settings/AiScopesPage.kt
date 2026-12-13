package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.data.Prefs

/** What Ponshi can use (N13): each kind of data AI may read, all on by default. */
@Composable
fun AiScopesPage(prefs: Prefs, onBack: () -> Unit) {
    var off by remember { mutableStateOf(prefs.aiScopesOff) }
    val name = remember { ChatGptPersona.fromPrefs(prefs).botName }
    SettingsPage(title = "What $name can use", onBack = onBack) {
        SettingsCard {
            AiScope.entries.forEach { scope ->
                SwitchRow(scope.label, scope !in off) { on ->
                    off = if (on) off - scope else off + scope
                    prefs.aiScopesOff = off
                }
            }
        }
    }
}
