package com.vkpdeveloper.ftw.ui.compose.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.luminance
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Glass for the Glass style, modelled on iOS liquid glass.
 *
 * [GlassScaffold] draws a scene and records it into a layer. Every
 * [Modifier.glass] surface above it redraws its own slice of that layer,
 * blurred, bent at the rim by a lens shader (API 33+), tinted, and edged
 * with a light rim. Below API 31 there is no blur, so surfaces fall back to
 * a frosted tint. Nothing here animates on its own: it only redraws when
 * something moves.
 */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/**
 * Root for a Glass screen: [scene] behind, [content] on top. Glass surfaces
 * must sit in [content], never in [scene], or the layer would draw itself.
 */
@Composable
fun GlassScaffold(
    modifier: Modifier = Modifier,
    scene: @Composable BoxScope.() -> Unit = { GlassScene() },
    content: @Composable BoxScope.() -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { GlassBackdrop(layer) }
    Box(modifier) {
        Box(
            Modifier
                .matchParentSize()
                .onGloballyPositioned { backdrop.origin = it.positionInRoot() }
                .drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                },
            content = scene,
        )
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) { content() }
    }
}

/** A still, soft colour field: enough light and colour for glass to bend. */
@Composable
fun GlassScene(modifier: Modifier = Modifier.fillMaxSize()) {
    val dark = glassDark()
    val base = if (dark) Color(0xFF07080C) else Color(0xFFEDEFF4)
    val blobs = if (dark) {
        listOf(Color(0xFF2B4BFF), Color(0xFF8A2BE2), Color(0xFF00B3A4), Color(0xFFFF7A3D))
    } else {
        listOf(Color(0xFF8FB2FF), Color(0xFFD6A8FF), Color(0xFF8FE3D6), Color(0xFFFFC59E))
    }
    val alpha = if (dark) 0.55f else 0.75f
    Canvas(modifier) {
        drawRect(base)
        val spots = listOf(Offset(0.15f, 0.12f), Offset(0.9f, 0.32f), Offset(0.2f, 0.7f), Offset(0.85f, 0.92f))
        spots.forEachIndexed { i, s ->
            val center = Offset(size.width * s.x, size.height * s.y)
            val r = size.maxDimension * 0.55f
            drawCircle(Brush.radialGradient(listOf(blobs[i].copy(alpha = alpha), Color.Transparent), center, r), r, center)
        }
    }
}

/**
 * A liquid glass surface. Put it on the container, before padding:
 * `Modifier.glass(cornerRadius = 28.dp).padding(16.dp)`.
 * Pills: pass a corner radius of half the height or more; the lens clamps it.
 * With no [GlassScaffold] above, it draws the frosted fallback.
 */
fun Modifier.glass(
    cornerRadius: Dp = 28.dp,
    blur: Dp = 18.dp,
    lensDepth: Dp = 14.dp,
    tint: Color = Color.Unspecified,
    /** Any outline; [cornerRadius] still sets the lens curve. */
    shape: Shape = RoundedCornerShape(cornerRadius),
    /** Off for slices of a longer surface, whose own rim is drawn elsewhere. */
    rim: Boolean = true,
): Modifier = composed {
    val backdrop = LocalGlassBackdrop.current
    val dark = glassDark()
    val fill = if (tint != Color.Unspecified) tint else if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.38f)
    val rimTop = if (dark) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.95f)
    val rimBottom = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.08f)
    val slice = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    this
        .onGloballyPositioned { position = it.positionInRoot() }
        .drawWithCache {
            val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
            val radiusPx = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
            val effect = glassEffect(blur.toPx(), lensDepth.toPx(), radiusPx, size.width, size.height)
            val rimBrush = Brush.linearGradient(listOf(rimTop, rimBottom, rimTop.copy(alpha = rimTop.alpha * 0.4f)), Offset.Zero, Offset(size.width, size.height))
            val stroke = Stroke(width = 1.dp.toPx())
            onDrawWithContent {
                clipPath(path) {
                    if (backdrop != null && effect != null) {
                        val offset = position - backdrop.origin
                        slice.record {
                            translate(-offset.x, -offset.y) { drawLayer(backdrop.layer) }
                        }
                        slice.renderEffect = effect
                        drawLayer(slice)
                        drawRect(fill)
                    } else {
                        // No live blur: a denser frost so text stays readable.
                        drawRect(if (dark) Color(0xCC1A1C22) else Color(0xD9F4F5F8))
                    }
                }
                if (rim) drawPath(path, rimBrush, style = stroke)
                drawContent()
            }
        }
}

/** Blur, then (API 33+) the rim lens on top. Null below API 31: no live blur. */
private fun glassEffect(blur: Float, depth: Float, radius: Float, w: Float, h: Float): androidx.compose.ui.graphics.RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || w <= 0f || h <= 0f) return null
    val blurEffect = RenderEffect.createBlurEffect(blur.coerceAtLeast(0.1f), blur.coerceAtLeast(0.1f), Shader.TileMode.CLAMP)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || depth <= 0f) return blurEffect.asComposeRenderEffect()
    val lens = RuntimeShader(LENS).apply {
        setFloatUniform("size", w, h)
        setFloatUniform("radius", radius)
        setFloatUniform("depth", depth)
        setFloatUniform("edge", (minOf(w, h) * 0.35f).coerceAtLeast(1f))
    }
    val lensEffect = RenderEffect.createRuntimeShaderEffect(lens, "content")
    return RenderEffect.createChainEffect(lensEffect, blurEffect).asComposeRenderEffect()
}

// Pulls samples inward near the rim, so the edge magnifies and bends what is
// behind it, like the rim of a lens. The middle stays flat.
private const val LENS = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float depth;
uniform float edge;

float roundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

half4 main(float2 coord) {
    float2 half_size = size * 0.5;
    float2 p = coord - half_size;
    float inside = -roundRect(p, half_size, radius);
    float t = clamp(1.0 - inside / edge, 0.0, 1.0);
    float bend = t * t * t * depth;
    float2 dir = p / max(length(p), 0.0001);
    return content.eval(coord - dir * bend);
}
"""

/** iOS-style squish: a pressed glass control swells a little on a soft spring. */
fun Modifier.glassPress(source: InteractionSource, pressedScale: Float = 1.06f): Modifier = composed {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "glassPress",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Glass follows FTW's ink, not the system theme: home can be dark while the
 * system is light, and light text needs the dark scene behind it.
 */
@Composable
internal fun glassDark(): Boolean = FtwTheme.colors.primary.luminance() > 0.5f
