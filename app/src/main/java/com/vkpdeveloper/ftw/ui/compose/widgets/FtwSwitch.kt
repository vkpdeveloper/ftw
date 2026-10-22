package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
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
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = FtwTheme.colors.primaryInverse,
            checkedTrackColor = FtwTheme.colors.primary,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = FtwTheme.colors.primaryTrans50,
            uncheckedTrackColor = FtwTheme.colors.primaryShade,
            uncheckedBorderColor = FtwTheme.colors.primaryTrans50,
        ),
    )
}
