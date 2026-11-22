package com.vkpdeveloper.ftw.ui.compose.widgets

import android.graphics.Matrix
import android.graphics.SweepGradient
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

private const val FINISH_MS = 1400
private const val LOOP_MS = 2200

/**
 * A hairline outline. While [moving] a short light runs around it, and once
 * it stops the current lap finishes and the light goes out. Only the
 * assistant sets [moving], and only while it listens or thinks, so nothing
 * redraws forever.
 *
 * A modifier node rather than `composed {}`: every settings card and sheet
 * carries one, and a node costs nothing to recompose.
 */
@Composable
fun Modifier.edgeLight(
    shape: Shape,
    moving: Boolean = false,
    width: Dp = 1.dp,
    color: Color = Color.Unspecified,
): Modifier = this then EdgeLightElement(
    shape = shape,
    moving = moving,
    width = width,
    ink = if (color == Color.Unspecified) FtwTheme.colors.primary else color,
)

private data class EdgeLightElement(
    val shape: Shape,
    val moving: Boolean,
    val width: Dp,
    val ink: Color,
) : ModifierNodeElement<EdgeLightNode>() {
    override fun create() = EdgeLightNode(shape, moving, width, ink)

    override fun update(node: EdgeLightNode) = node.update(shape, moving, width, ink)
}

private class EdgeLightNode(
    private var shape: Shape,
    private var moving: Boolean,
    private var width: Dp,
    private var ink: Color,
) : Modifier.Node(), DrawModifierNode {
    // Starts at rest: nothing runs when a surface first appears.
    private val lap = Animatable(1f)
    private var lapJob: Job? = null
    private val light = LightShader()

    override fun onAttach() = runLap()

    fun update(shape: Shape, moving: Boolean, width: Dp, ink: Color) {
        this.shape = shape
        this.width = width
        this.ink = ink
        if (moving != this.moving) {
            this.moving = moving
            runLap()
        }
        invalidateDraw()
    }

    private fun runLap() {
        lapJob?.cancel()
        lapJob = coroutineScope.launch {
            if (moving) {
                while (true) {
                    if (lap.value >= 1f) lap.snapTo(0f)
                    lap.animateTo(1f, tween(((1f - lap.value) * LOOP_MS).toInt().coerceAtLeast(1), easing = LinearEasing))
                }
            } else if (lap.value < 1f) {
                lap.animateTo(1f, tween(((1f - lap.value) * FINISH_MS).toInt().coerceAtLeast(1), easing = EaseOut))
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val outline = shape.createOutline(size, layoutDirection, this)
        val stroke = Stroke(width.toPx())
        drawOutline(outline, ink.copy(alpha = ink.alpha * 0.12f), style = stroke)
        val t = lap.value
        if (t <= 0f || t >= 1f) return
        // A running light stays bright; the last lap fades out as it ends.
        val strength = if (moving) 1f else sin(PI * t).toFloat()
        drawOutline(
            outline,
            light.brush(size, ink.copy(alpha = ink.alpha * 0.9f), -90f + 360f * t),
            alpha = strength,
            style = stroke,
        )
    }
}

private val EaseOut = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

/**
 * A sweep gradient that is clear apart from one bright arc. Built once per
 * size and colour; each frame only turns it.
 */
private class LightShader {
    private var size = Size.Unspecified
    private var light = Color.Unspecified
    private var shader: SweepGradient? = null
    private var brush: Brush? = null
    private val turn = Matrix()

    fun brush(size: Size, light: Color, degrees: Float): Brush {
        val cx = size.width / 2
        val cy = size.height / 2
        var sweep = shader
        if (sweep == null || size != this.size || light != this.light) {
            val clear = light.copy(alpha = 0f).toArgb()
            val bright = light.toArgb()
            sweep = SweepGradient(cx, cy, intArrayOf(clear, bright, clear, clear), floatArrayOf(0f, 0.09f, 0.18f, 1f))
            shader = sweep
            brush = ShaderBrush(sweep)
            this.size = size
            this.light = light
        }
        turn.setRotate(degrees, cx, cy)
        sweep.setLocalMatrix(turn)
        return brush!!
    }
}
