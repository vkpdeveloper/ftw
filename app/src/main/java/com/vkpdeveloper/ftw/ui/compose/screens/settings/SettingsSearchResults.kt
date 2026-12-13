package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * The Settings page while its dock pill has text: the settings that match,
 * each with the page it lives on. [onPick] opens that page.
 */
@Composable
internal fun SettingsSearchResults(query: String, onPick: (SettingsSearchIndex.Entry) -> Unit) {
    val results = remember(query) { SettingsSearchIndex.find(query) }
    if (results.isEmpty()) {
        SettingsNote("No settings match")
        return
    }
    SettingsCard {
        results.forEach { entry ->
            NavRow(entry.label, subtitle = entry.place) { onPick(entry) }
        }
    }
}
