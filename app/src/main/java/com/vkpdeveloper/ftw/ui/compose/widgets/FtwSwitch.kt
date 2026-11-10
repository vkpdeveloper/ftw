package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Material switch drawn in the launcher's ink instead of the Material
 * purple, so it reads as part of the same black/white (or inked) UI.
 */
@Composable
fun FtwSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val ink = FtwTheme.colors
    // The theme's defaults are cached; only the inked copy is built, once per theme.
    val defaults = SwitchDefaults.colors()
    val colors = remember(ink, defaults) {
        defaults.copy(
            checkedThumbColor = ink.primaryInverse,
            checkedTrackColor = ink.primary,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = ink.primaryTrans50,
            uncheckedTrackColor = ink.primaryShade,
            uncheckedBorderColor = ink.primaryTrans50,
        )
    }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = colors,
    )
}
