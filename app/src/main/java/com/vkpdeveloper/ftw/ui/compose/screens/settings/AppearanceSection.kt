package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.os.Build
import android.view.WindowInsets
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.homeline.LineKindRow
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.otp.ShowCodesRow
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFont
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController

private val THEMES = listOf(
    "Dark" to AppCompatDelegate.MODE_NIGHT_YES,
    "Light" to AppCompatDelegate.MODE_NIGHT_NO,
    "System" to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
)

private val TEXT_SIZES = listOf(
    Constants.TextSize.ONE,
    Constants.TextSize.TWO,
    Constants.TextSize.THREE,
    Constants.TextSize.FOUR,
    Constants.TextSize.FIVE,
    Constants.TextSize.SIX,
    Constants.TextSize.SEVEN,
)

@Composable
fun AppearancePage(
    prefs: Prefs,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onEnable: EnableCapability,
) {
    val context = LocalContext.current
    var font by remember { mutableStateOf(FtwFontController.selected) }
    var ink by remember { mutableStateOf(FtwInkController.selected) }
    var statusBar by remember { mutableStateOf(prefs.showStatusBar) }
    var keyboard by remember { mutableStateOf(prefs.autoShowKeyboard) }

    fun setStatusBar(show: Boolean) {
        prefs.showStatusBar = show
        statusBar = show
        val activity = context as? Activity ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (show) activity.window.insetsController?.show(WindowInsets.Type.statusBars())
            else activity.window.insetsController?.hide(WindowInsets.Type.statusBars())
        } else {
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility = if (show) {
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            } else {
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
            }
        }
    }

    fun setKeyboard(on: Boolean) {
        // Turning it off the first time explains what changes.
        if (!on && !prefs.keyboardMessageShown) {
            viewModel.showDialog.postValue(Constants.Dialog.KEYBOARD)
            prefs.keyboardMessageShown = true
        }
        prefs.autoShowKeyboard = on
        keyboard = on
    }

    SettingsPage(title = "Appearance", onBack = onBack) {
        SettingsCard {
            ChoiceRow(
                title = "Font",
                options = FtwFont.entries.map { it.displayName },
                selected = FtwFont.entries.indexOf(font),
                optionStyle = { rowStyle().copy(fontFamily = FtwFont.entries[it].family) },
                onSelect = {
                    // Applies live across the launcher, no restart.
                    font = FtwFont.entries[it]
                    FtwFontController.select(prefs, font)
                },
            )
            ChoiceRow(
                title = "Ink",
                options = FtwInk.entries.map { it.displayName },
                selected = FtwInk.entries.indexOf(ink),
                optionStyle = { rowStyle().copy(color = FtwInk.entries[it].bright) },
                onSelect = {
                    ink = FtwInk.entries[it]
                    FtwInkController.select(prefs, ink)
                },
            )
            ChoiceRow(
                title = "Theme",
                subtitle = "For pages outside home",
                options = THEMES.map { it.first },
                selected = THEMES.indexOfFirst { it.second == prefs.appTheme }.coerceAtLeast(0),
                onSelect = {
                    val mode = THEMES[it].second
                    if (prefs.appTheme != mode) {
                        prefs.appTheme = mode
                        (context as? Activity)?.recreate()
                    }
                },
            )
        }

        GroupLabel("Text size")
        Segmented(
            options = (1..TEXT_SIZES.size).map { it.toString() },
            selected = TEXT_SIZES.indexOf(prefs.textSizeScale),
        ) {
            val scale = TEXT_SIZES[it]
            if (prefs.textSizeScale != scale) {
                prefs.textSizeScale = scale
                (context as? Activity)?.recreate()
            }
        }

        SettingsCard {
            SwitchRow("Status bar", statusBar) { setStatusBar(it) }
            SwitchRow("Keyboard opens with search", keyboard) { setKeyboard(it) }
            ShowCodesRow(prefs, onEnable)
        }

        SettingsCard(label = "Above the dock") {
            HomeLineKind.entries.forEach { LineKindRow(it, prefs, onEnable) }
        }
    }
}
