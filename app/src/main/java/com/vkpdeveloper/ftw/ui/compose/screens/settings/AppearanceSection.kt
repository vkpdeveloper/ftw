package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.os.Build
import android.view.WindowInsets
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isDarkThemeOn
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFont
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun AppearanceSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    val context = LocalContext.current
    var keyboardText by remember { mutableStateOf(context.getString(if (prefs.autoShowKeyboard) R.string.on else R.string.off)) }
    var statusBarText by remember { mutableStateOf(context.getString(if (prefs.showStatusBar) R.string.on else R.string.off)) }
    var showThemeSelector by remember { mutableStateOf(false) }
    var showTextSizeSelector by remember { mutableStateOf(false) }
    var showFontSelector by remember { mutableStateOf(false) }
    var fontText by remember { mutableStateOf(FtwFontController.selected.displayName) }
    var showInkSelector by remember { mutableStateOf(false) }
    var inkText by remember { mutableStateOf(FtwInkController.selected.displayName) }
    var themeText by remember {
        mutableStateOf(
            when (prefs.appTheme) {
                AppCompatDelegate.MODE_NIGHT_YES -> context.getString(R.string.dark)
                AppCompatDelegate.MODE_NIGHT_NO -> context.getString(R.string.light)
                else -> context.getString(R.string.system_default)
            }
        )
    }
    var textSizeValue by remember {
        mutableStateOf(
            when (prefs.textSizeScale) {
                Constants.TextSize.ONE -> "1"
                Constants.TextSize.TWO -> "2"
                Constants.TextSize.THREE -> "3"
                Constants.TextSize.FOUR -> "4"
                Constants.TextSize.FIVE -> "5"
                Constants.TextSize.SIX -> "6"
                Constants.TextSize.SEVEN -> "7"
                else -> "--"
            }
        )
    }

    fun toggleStatusBar() {
        prefs.showStatusBar = !prefs.showStatusBar
        statusBarText = context.getString(if (prefs.showStatusBar) R.string.on else R.string.off)
        val activity = context as? Activity ?: return
        if (prefs.showStatusBar) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                activity.window.insetsController?.show(WindowInsets.Type.statusBars())
            else @Suppress("DEPRECATION")
                activity.window.decorView.systemUiVisibility =
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                activity.window.insetsController?.hide(WindowInsets.Type.statusBars())
            else @Suppress("DEPRECATION")
                activity.window.decorView.systemUiVisibility =
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
        }
    }

    fun toggleKeyboard() {
        if (prefs.autoShowKeyboard && prefs.keyboardMessageShown.not()) {
            viewModel.showDialog.postValue(Constants.Dialog.KEYBOARD)
            prefs.keyboardMessageShown = true
        } else {
            prefs.autoShowKeyboard = !prefs.autoShowKeyboard
            keyboardText = context.getString(if (prefs.autoShowKeyboard) R.string.on else R.string.off)
        }
    }

    fun updateTheme(appTheme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == appTheme) return
        prefs.appTheme = appTheme
        themeText = when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> context.getString(R.string.dark)
            AppCompatDelegate.MODE_NIGHT_NO -> context.getString(R.string.light)
            else -> context.getString(R.string.system_default)
        }
        (context as? Activity)?.recreate()
    }

    fun updateTextSize(scale: Float) {
        if (prefs.textSizeScale == scale) return
        prefs.textSizeScale = scale
        (context as? Activity)?.recreate()
    }

    fun updateFont(font: FtwFont) {
        // Applies in real time across the whole launcher — no recreate needed.
        if (FtwFontController.selected == font) return
        FtwFontController.select(prefs, font)
        fontText = font.displayName
    }

    fun updateInk(ink: FtwInk) {
        // Applies in real time across the whole launcher — no recreate needed.
        if (FtwInkController.selected == ink) return
        FtwInkController.select(prefs, ink)
        inkText = ink.displayName
    }

    AccordionSection(
        title = context.getString(R.string.appearance),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        // Auto show keyboard
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { toggleKeyboard() }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.auto_show_keyboard), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = keyboardText, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Notification bar (status bar)
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { toggleStatusBar() }
                .padding(top = 16.dp, bottom = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.notification_bar), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = statusBarText, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }

        // Theme mode
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showThemeSelector = !showThemeSelector; showTextSizeSelector = false; showFontSelector = false; showInkSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.theme_mode), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = themeText, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
        if (showThemeSelector) {
            OptionSelector(
                options = listOf(
                    context.getString(R.string.light),
                    context.getString(R.string.dark),
                    context.getString(R.string.system_default),
                ),
                selectedIndex = when (prefs.appTheme) {
                    AppCompatDelegate.MODE_NIGHT_NO -> 0
                    AppCompatDelegate.MODE_NIGHT_YES -> 1
                    else -> 2
                },
                onSelect = { idx ->
                    when (idx) {
                        0 -> updateTheme(AppCompatDelegate.MODE_NIGHT_NO)
                        1 -> updateTheme(AppCompatDelegate.MODE_NIGHT_YES)
                        2 -> updateTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
                    }
                    showThemeSelector = false
                },
            )
        }

        // Text size
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showTextSizeSelector = !showTextSizeSelector; showThemeSelector = false; showFontSelector = false; showInkSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.text_size), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = textSizeValue, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
        if (showTextSizeSelector) {
            NumberSelector(range = 1..7, onSelect = { num ->
                val scale = when (num) {
                    1 -> Constants.TextSize.ONE
                    2 -> Constants.TextSize.TWO
                    3 -> Constants.TextSize.THREE
                    4 -> Constants.TextSize.FOUR
                    5 -> Constants.TextSize.FIVE
                    6 -> Constants.TextSize.SIX
                    7 -> Constants.TextSize.SEVEN
                    else -> Constants.TextSize.FOUR
                }
                updateTextSize(scale)
            })
        }

        // Font
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showFontSelector = !showFontSelector; showThemeSelector = false; showTextSizeSelector = false; showInkSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.font), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = fontText, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
        if (showFontSelector) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .background(FtwTheme.colors.primaryShadeDark)
                    .padding(vertical = 4.dp),
            ) {
                FtwFont.entries.forEach { font ->
                    val selected = FtwFontController.selected == font
                    Box(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { updateFont(font); showFontSelector = false }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        // Render each option in its own typeface so the user
                        // previews the look before committing.
                        FtwText(
                            text = font.displayName,
                            style = (if (selected) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall)
                                .copy(fontFamily = font.family),
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                        if (selected) {
                            FtwText(text = "✓", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd))
                        }
                    }
                }
            }
        }

        // Ink (text color)
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showInkSelector = !showInkSelector; showThemeSelector = false; showTextSizeSelector = false; showFontSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.ink), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            FtwText(text = inkText, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
        }
        if (showInkSelector) {
            val darkTheme = context.isDarkThemeOn()
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .background(FtwTheme.colors.primaryShadeDark)
                    .padding(vertical = 4.dp),
            ) {
                FtwInk.entries.chunked(3).forEach { row ->
                    androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxWidth()) {
                        row.forEach { ink ->
                            val selected = FtwInkController.selected == ink
                            Box(
                                modifier = Modifier.weight(1f)
                                    .clickable { updateInk(ink); showInkSelector = false }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                // Render each option in its own ink so the user
                                // previews the color before committing.
                                FtwText(
                                    text = (if (selected) "✓ " else "") + ink.displayName,
                                    style = if (selected) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
                                    color = if (darkTheme) ink.bright else ink.deep,
                                    modifier = Modifier.align(Alignment.CenterStart),
                                )
                            }
                        }
                        repeat(3 - row.size) { Box(modifier = Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
