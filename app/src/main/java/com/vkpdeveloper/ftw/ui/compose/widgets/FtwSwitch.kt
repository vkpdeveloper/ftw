package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

/**
 * Material switch drawn in the launcher's ink instead of the Material
 * purple, so it reads as part of the same black/white (or inked) UI.
 * In Glass it is a liquid toggle instead (see [GlassSwitch]).
 *
 * [interactionSource] lets a parent row's press reach the Glass toggle when
 * the row owns the click ([onCheckedChange] null).
 */
@Composable
fun FtwSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
) {
    if (isGlass) {
        GlassSwitch(checked, onCheckedChange, modifier, interactionSource ?: remember { MutableInteractionSource() })
        return
    }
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

/**
 * iOS-style liquid toggle: a capsule track tinted with ink when on, and a
 * white thumb. While pressed the thumb swells past the track into a clear
 * lens; on a flip it slides on a loose spring and overshoots a little.
 * Animates only on press and on a change of [checked].
 */
@Composable
private fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier,
    source: MutableInteractionSource,
) {
    val ink = FtwTheme.colors.primary
    val pressed by source.collectIsPressedAsState()
    val position by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow),
        label = "switchPosition",
    )
    val lens by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "switchLens",
    )
    val track by animateColorAsState(
        // Off keeps enough ink to read as a switch on a bright or busy wallpaper.
        targetValue = if (checked) ink.copy(alpha = 0.55f) else ink.copy(alpha = 0.24f),
        animationSpec = tween(220),
        label = "switchTrack",
    )
    val clickable = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            interactionSource = source,
            indication = null,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        )
    } else Modifier
    Canvas(modifier.then(clickable).size(width = 52.dp, height = 32.dp)) {
        val pad = 2.dp.toPx()
        val h = size.height
        drawRoundRect(track, cornerRadius = CornerRadius(h / 2f))

        // The resting thumb fills the track's height; pressed, it grows wider and
        // a little taller than the track.
        val rest = h - pad * 2
        val thumbW = rest * lerp(1f, 1.5f, lens)
        val thumbH = rest * lerp(1f, 1.22f, lens)
        val left = pad + thumbW / 2f
        val right = size.width - pad - thumbW / 2f
        val cx = lerp(left, right, position)
        val topLeft = Offset(cx - thumbW / 2f, h / 2f - thumbH / 2f)
        val thumbSize = Size(thumbW, thumbH)
        val corner = CornerRadius(thumbH / 2f)

        // Soft shadow under the solid thumb, gone once it turns to glass.
        drawRoundRect(
            Color.Black.copy(alpha = 0.18f * (1f - lens)),
            topLeft = topLeft + Offset(0f, 1.5.dp.toPx()),
            size = thumbSize,
            cornerRadius = corner,
        )
        // Solid white at rest, nearly clear while held, so the track shows through.
        drawRoundRect(Color.White.copy(alpha = lerp(1f, 0.16f, lens)), topLeft = topLeft, size = thumbSize, cornerRadius = corner)
        if (lens > 0f) {
            // Lens light: bright at the top rim, a faint inner sheen, darker low edge.
            drawRoundRect(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.35f * lens), Color.Transparent),
                    startY = topLeft.y,
                    endY = topLeft.y + thumbH * 0.6f,
                ),
                topLeft = topLeft,
                size = thumbSize,
                cornerRadius = corner,
            )
            drawRoundRect(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.95f * lens), Color.White.copy(alpha = 0.15f * lens)),
                    startY = topLeft.y,
                    endY = topLeft.y + thumbH,
                ),
                topLeft = topLeft,
                size = thumbSize,
                cornerRadius = corner,
                style = Stroke(1.dp.toPx()),
            )
        }
    }
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction
