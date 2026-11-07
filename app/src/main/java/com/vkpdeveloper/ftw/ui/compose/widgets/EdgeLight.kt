package com.vkpdeveloper.ftw.ui.compose.widgets

import android.graphics.Matrix
import android.graphics.SweepGradient
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlin.math.PI
import kotlin.math.sin

private const val ONCE_MS = 1400
private const val LOOP_MS = 2200

/**
 * A hairline outline with a short light that runs once around it when the
 * surface first appears, then rests. While [moving] the light keeps going,
 * and once it stops the current lap finishes and the light goes out. Only
 * the assistant sets [moving], and only while it listens or thinks, so
 * nothing redraws forever.
 */
fun Modifier.edgeLight(
    shape: Shape,
    moving: Boolean = false,
    width: Dp = 1.dp,
    color: Color = Color.Unspecified,
): Modifier = composed {
    val ink = if (color == Color.Unspecified) FtwTheme.colors.primary else color
    val lap = remember { Animatable(0f) }
    LaunchedEffect(moving) {
        if (moving) {
            while (true) {
                if (lap.value >= 1f) lap.snapTo(0f)
                lap.animateTo(1f, tween(((1f - lap.value) * LOOP_MS).toInt().coerceAtLeast(1), easing = LinearEasing))
            }
        } else if (lap.value < 1f) {
            lap.animateTo(1f, tween(((1f - lap.value) * ONCE_MS).toInt().coerceAtLeast(1), easing = EaseOut))
        }
    }
    drawWithContent {
        drawContent()
        val outline = shape.createOutline(size, layoutDirection, this)
        val stroke = Stroke(width.toPx())
        drawOutline(outline, ink.copy(alpha = ink.alpha * 0.12f), style = stroke)
        val t = lap.value
        if (t <= 0f || t >= 1f) return@drawWithContent
        // A running light stays bright; a single lap fades in and out at its ends.
        val strength = if (moving) 1f else sin(PI * t).toFloat()
        drawOutline(outline, LightBrush(ink.copy(alpha = ink.alpha * 0.9f * strength), -90f + 360f * t), style = stroke)
    }
}

private val EaseOut = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

/** A sweep gradient that is clear apart from one bright arc, turned to [degrees]. */
private class LightBrush(private val light: Color, private val degrees: Float) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val cx = size.width / 2
        val cy = size.height / 2
        val clear = light.copy(alpha = 0f).toArgb()
        val bright = light.toArgb()
        return SweepGradient(
            cx,
            cy,
            intArrayOf(clear, bright, clear, clear),
            floatArrayOf(0f, 0.09f, 0.18f, 1f),
        ).apply { setLocalMatrix(Matrix().apply { setRotate(degrees, cx, cy) }) }
    }

    override fun equals(other: Any?) = other is LightBrush && other.light == light && other.degrees == degrees

    override fun hashCode() = 31 * light.hashCode() + degrees.hashCode()
}
