package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.os.Build
import android.view.WindowInsets
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import com.vkpdeveloper.ftw.helper.isFtwDefault
import com.vkpdeveloper.ftw.helper.isDarkThemeOn
import com.vkpdeveloper.ftw.helper.openUrl
import com.vkpdeveloper.ftw.helper.setPlainWallpaper
import com.vkpdeveloper.ftw.helper.showToast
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
    var wallpaperText by remember { mutableStateOf(context.getString(if (prefs.dailyWallpaper) R.string.on else R.string.off)) }
    var statusBarText by remember { mutableStateOf(context.getString(if (prefs.showStatusBar) R.string.on else R.string.off)) }
    var showThemeSelector by remember { mutableStateOf(false) }
    var showTextSizeSelector by remember { mutableStateOf(false) }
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

    fun toggleWallpaper() {
        if (!prefs.dailyWallpaper && viewModel.isFtwDefault.value == false) {
            context.showToast(R.string.set_as_default_launcher_first)
            return
        }
        prefs.dailyWallpaper = !prefs.dailyWallpaper
        wallpaperText = context.getString(if (prefs.dailyWallpaper) R.string.on else R.string.off)
        if (prefs.dailyWallpaper) {
            viewModel.setWallpaperWorker()
            if (isFtwDefault(context)) context.showToast(context.getString(R.string.your_wallpaper_will_update_shortly))
            else context.showToast(context.getString(R.string.olauncher_is_not_default_launcher), Toast.LENGTH_LONG)
        } else viewModel.cancelWallpaperWorker()
    }

    fun removeWallpaper() {
        setPlainWallpaper(context, android.R.color.black)
        if (!prefs.dailyWallpaper) return
        prefs.dailyWallpaper = false
        wallpaperText = context.getString(R.string.off)
        viewModel.cancelWallpaperWorker()
    }

    fun updateTheme(appTheme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == appTheme) return
        prefs.appTheme = appTheme
        themeText = when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> context.getString(R.string.dark)
            AppCompatDelegate.MODE_NIGHT_NO -> context.getString(R.string.light)
            else -> context.getString(R.string.system_default)
        }
        if (prefs.dailyWallpaper) {
            when (appTheme) {
                AppCompatDelegate.MODE_NIGHT_YES -> setPlainWallpaper(context, android.R.color.black)
                AppCompatDelegate.MODE_NIGHT_NO -> setPlainWallpaper(context, android.R.color.white)
                else -> {
                    if (context.isDarkThemeOn()) setPlainWallpaper(context, android.R.color.black)
                    else setPlainWallpaper(context, android.R.color.white)
                }
            }
            viewModel.setWallpaperWorker()
        }
        (context as? Activity)?.recreate()
    }

    fun updateTextSize(scale: Float) {
        if (prefs.textSizeScale == scale) return
        prefs.textSizeScale = scale
        (context as? Activity)?.recreate()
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

        // Daily wallpaper
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { toggleWallpaper() }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.daily_wallpaper_update),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp)
                    .clickable { context.openUrl(prefs.dailyWallpaperUrl) },
            )
            FtwText(text = wallpaperText, style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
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
                .clickable { showThemeSelector = !showThemeSelector; showTextSizeSelector = false }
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
                .clickable { showTextSizeSelector = !showTextSizeSelector; showThemeSelector = false }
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
    }
}
