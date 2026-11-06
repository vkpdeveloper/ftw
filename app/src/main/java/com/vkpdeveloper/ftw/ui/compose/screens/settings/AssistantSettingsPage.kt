package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.assistant.AssistantActivity
import com.vkpdeveloper.ftw.assistant.AssistantConversation
import com.vkpdeveloper.ftw.assistant.AssistantOverlayService
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import kotlinx.coroutines.launch

private val MODELS = listOf("fast" to "Fast", "chat" to "Same as chat")
private val READ_ALOUD = listOf("off" to "Off", "headphones" to "With headphones", "always" to "Always")

/**
 * The assistant over apps, apart from Chat: timers, calls and apps work with
 * no AI account, so turning Chat off leaves it alone.
 */
@Composable
fun AssistantPage(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(prefs.assistantEnabled) }
    var model by remember { mutableStateOf(prefs.assistantModel) }
    var readAloud by remember { mutableStateOf(prefs.assistantReadAloud) }
    var requests by remember { mutableStateOf(todaysRequests(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { requests = todaysRequests(context) }
    var defaultLauncher by remember { mutableStateOf(context.isDefaultLauncher()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { defaultLauncher = context.isDefaultLauncher() }
    // Setup finishes in the capsule over this page, so the switch follows the pref live.
    DisposableEffect(prefs) {
        val shared = context.getSharedPreferences("com.vkpdeveloper.ftw", Context.MODE_PRIVATE)
        val listener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == "ASSISTANT_ENABLED") on = prefs.assistantEnabled
            }
        shared.registerOnSharedPreferenceChangeListener(listener)
        onDispose { shared.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    SettingsPage(title = "Assistant", onBack = onBack) {
        SettingsCard {
            SwitchRow(
                "Assistant over apps",
                on && defaultLauncher,
                subtitle = if (defaultLauncher) null else "Needs ftw as your home app",
            ) {
                if (it) {
                    context.startActivity(AssistantActivity.intent(context, enable = true))
                } else {
                    prefs.assistantEnabled = false
                    AssistantOverlayService.sync(context)
                    scope.launch { runCatching { AppConfigStore.snapshotNow(context) } }
                }
            }
        }
        if (on) {
            SettingsCard {
                ChoiceRow(
                    title = "Model",
                    options = MODELS.map { it.second },
                    selected = MODELS.indexOfFirst { it.first == model }.coerceAtLeast(0),
                    onSelect = {
                        model = MODELS[it].first
                        prefs.assistantModel = model
                    },
                )
                ChoiceRow(
                    title = "Read replies aloud",
                    options = READ_ALOUD.map { it.second },
                    selected = READ_ALOUD.indexOfFirst { it.first == readAloud }.coerceAtLeast(0),
                    onSelect = {
                        readAloud = READ_ALOUD[it].first
                        prefs.assistantReadAloud = readAloud
                        scope.launch { runCatching { AppConfigStore.snapshotNow(context) } }
                    },
                )
            }
        }
        if (requests.isNotEmpty()) {
            SettingsCard(label = "Today's requests") {
                requests.forEach { (asked, answer) -> SettingsItem(title = asked, subtitle = answer) }
                ActionRow("Kept until 6 AM for follow-ups", "Clear") {
                    AssistantConversation.stored(context).clear()
                    requests = emptyList()
                }
            }
        }
    }
}

/** Newest first, each request with the start of its answer. */
private fun todaysRequests(context: Context): List<Pair<String, String>> =
    AssistantConversation.today(context).messages.chunked(2).reversed().map { (asked, answer) ->
        asked.text.trim() to answer.text.trim().lineSequence().first().take(120)
    }
