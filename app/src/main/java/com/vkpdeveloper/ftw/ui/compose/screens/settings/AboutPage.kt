package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast

/** The repository the updater already downloads releases from (see GitHubRelease). */
internal const val SOURCE_CODE_URL = "https://github.com/vkpdeveloper/ftw"

/** Settings > About CalmOS: the version, help, privacy and where the code lives. */
@Composable
fun AboutPage(
    prefs: Prefs,
    onBack: () -> Unit,
    onOpen: (SettingsPane) -> Unit,
    onShowTour: () -> Unit,
) {
    val context = LocalContext.current
    var tips by remember { mutableStateOf(prefs.tipsEnabled) }
    SettingsPage(title = "About CalmOS", onBack = onBack) {
        SettingsCard {
            ValueRow("Version", BuildConfig.VERSION_NAME)
        }
        SettingsCard(label = "Help") {
            NavRow("Show the tour again", onClick = onShowTour)
            SwitchRow("Daily tip", tips, subtitle = "A short tip on home once a day") {
                prefs.tipsEnabled = it
                tips = it
            }
        }
        SettingsCard {
            NavRow("Privacy", subtitle = "What stays on this phone, and usage sharing") { onOpen(SettingsPane.PRIVACY) }
            NavRow("Source code", subtitle = SOURCE_CODE_URL.removePrefix("https://")) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_CODE_URL))) }
                    .onFailure { context.showToast("No browser to open it") }
            }
        }
    }
}

/** Settings > About CalmOS > Privacy: what leaves the phone, and the usage switch. */
@Composable
fun PrivacyPage(prefs: Prefs, onBack: () -> Unit) {
    var shareUsage by remember { mutableStateOf(prefs.shareUsage) }
    SettingsPage(title = "Privacy", onBack = onBack) {
        SettingsNote(
            "CalmOS keeps your habits, money, tasks and settings on this phone. " +
                "Some features send things off it, and only once you turn them on: Backup, Computers and Ponshi.",
        )
        SettingsCard {
            SwitchRow(
                "Share anonymous usage",
                shareUsage,
                subtitle = "Which features you use, never what you type, your apps, contacts, messages or money",
            ) {
                // Analytics watches this pref: off stops sending at once.
                prefs.shareUsage = it
                shareUsage = it
            }
        }
    }
}
