package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.ai.voice.VoiceConfig
import com.vkpdeveloper.ftw.ai.voice.VoiceSettings
import java.util.Locale

/** Settings > AI > Languages (N60, A23): what speech listens for and what replies come back in. */
@Composable
fun AiLanguagesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { VoiceSettings(context) }
    var config by remember { mutableStateOf(settings.config) }
    fun save(next: VoiceConfig) {
        config = next
        settings.config = next
    }
    val phone = Locale.getDefault().toLanguageTag()
    val choices = remember { (listOf(phone) + VoiceConfig.CHOICES).distinctBy { it.lowercase() } }
    val spoken = config.speakIn.ifEmpty { listOf(phone) }

    SettingsPage(title = "Languages", onBack = onBack) {
        SettingsCard(label = "I speak") {
            choices.forEach { tag ->
                val on = tag in spoken
                SwitchRow(VoiceConfig.label(tag), checked = on) { checked ->
                    val next = if (checked) spoken + tag else spoken - tag
                    // At least one language, and the phone's alone is the same as none.
                    if (next.isNotEmpty() && next.size <= VoiceConfig.MAX_SPOKEN) {
                        save(config.copy(speakIn = if (next == listOf(phone)) emptyList() else next))
                    }
                }
            }
        }
        SettingsCard {
            val options = listOf("") + choices
            ChoiceRow(
                title = "Reply in",
                options = options.map { if (it.isEmpty()) "Same as I speak" else VoiceConfig.label(it) },
                selected = options.indexOf(config.replyIn).coerceAtLeast(0),
                onSelect = { save(config.copy(replyIn = options[it])) },
            )
        }
    }
}

/** "English (India), Hindi (India)" for the AI page row. */
fun languagesSummary(config: VoiceConfig): String =
    config.speakIn.ifEmpty { listOf(Locale.getDefault().toLanguageTag()) }
        .joinToString(", ") { Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()) }
