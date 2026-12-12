package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs

/* The Play build: Google Play updates the app, so Settings shows no Updates row. */

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun UpdatesRow(onClick: () -> Unit) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun UpdatesPage(prefs: Prefs, onBack: () -> Unit, installNow: Boolean, onInstallStarted: () -> Unit) {
    SettingsPage(title = stringResource(R.string.updates_title), onBack = onBack) {
        SettingsCard {
            ValueRow(stringResource(R.string.updates_this_phone), BuildConfig.VERSION_NAME)
        }
        SettingsNote(stringResource(R.string.updates_from_play))
    }
}
