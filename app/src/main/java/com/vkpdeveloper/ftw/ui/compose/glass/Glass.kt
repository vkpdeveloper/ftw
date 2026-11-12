package com.vkpdeveloper.ftw.ui.compose.glass

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlin.concurrent.thread

/**
 * Glass for the Glass style. The launcher window shows the phone's own
 * wallpaper (MainActivity sets FLAG_SHOW_WALLPAPER). That is another window,
 * so nothing here can sample or blur it: [GlassScaffold] lays a scrim over it
 * for the text, and [Modifier.glass] surfaces are a dense frost with a hint of
 * the wallpaper's main colour and a light rim. Nothing animates on its own.
 */
val LocalInGlassScaffold = staticCompositionLocalOf { false }

/**
 * Root for a Glass screen. [reading] is for pages of text (chat, setup),
 * which dim the wallpaper further so long lines stay easy to read.
 */
@Composable
fun GlassScaffold(
    modifier: Modifier = Modifier,
    reading: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val dark = glassDark()
    // How much the wallpaper fights the ink: light text on a bright wallpaper,
    // or dark text on a dark one, gets a denser scrim. Unknown sits in between.
    val wallpaper = WallpaperTint.color
    val clash = when {
        !wallpaper.isSpecified -> 0.5f
        dark -> wallpaper.luminance()
        else -> 1f - wallpaper.luminance()
    }
    val alpha = if (reading) lerpFloat(0.55f, 0.8f, clash) else lerpFloat(0.15f, 0.5f, clash)
    val scrim = if (dark) Color.Black.copy(alpha = alpha) else Color.White.copy(alpha = alpha)
    Box(modifier.background(scrim)) {
        CompositionLocalProvider(LocalInGlassScaffold provides true) { content() }
    }
}

/**
 * A glass surface. Put it on the container, before padding:
 * `Modifier.glass(cornerRadius = 28.dp).padding(16.dp)`.
 * [tint] is drawn over the frost, for pressed and selected states.
 */
fun Modifier.glass(
    cornerRadius: Dp = 28.dp,
    tint: Color = Color.Unspecified,
    /** Any outline; [cornerRadius] only sets the default one. */
    shape: Shape = RoundedCornerShape(cornerRadius),
    /** Off for slices of a longer surface, whose own rim is drawn elsewhere. */
    rim: Boolean = true,
): Modifier = composed {
    val dark = glassDark()
    val base = if (dark) Color(0xFF1A1C22) else Color(0xFFF4F5F8)
    val wallpaper = WallpaperTint.color
    val hue = if (wallpaper.isSpecified) lerp(base, wallpaper, if (dark) 0.22f else 0.14f) else base
    // Dense enough that text reads on any wallpaper, since there is no blur behind it.
    val frost = hue.copy(alpha = if (dark) 0.8f else 0.85f)
    val rimTop = if (dark) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.95f)
    val rimBottom = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.08f)
    drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val rimBrush = Brush.linearGradient(listOf(rimTop, rimBottom, rimTop.copy(alpha = rimTop.alpha * 0.4f)), Offset.Zero, Offset(size.width, size.height))
        val stroke = Stroke(width = 1.dp.toPx())
        onDrawWithContent {
            drawOutline(outline, frost)
            if (tint.isSpecified) drawOutline(outline, tint)
            if (rim) drawOutline(outline, rimBrush, style = stroke)
            drawContent()
        }
    }
}

/**
 * The wallpaper's main colour, so glass picks up a hint of it. Read through
 * [WallpaperColors] (API 27+), which needs no permission, unlike the bitmap.
 */
object WallpaperTint {
    var color by mutableStateOf(Color.Unspecified)
        private set
    private var started = false

    fun start(context: Context) {
        if (started || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
        started = true
        val manager = WallpaperManager.getInstance(context.applicationContext)
        manager.addOnColorsChangedListener({ colors, which ->
            if (which and WallpaperManager.FLAG_SYSTEM != 0) color = colors.tint()
        }, Handler(Looper.getMainLooper()))
        // A binder call: kept off the main thread at launch.
        thread(name = "wallpaper-tint") { color = manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM).tint() }
    }

    @RequiresApi(Build.VERSION_CODES.O_MR1)
    private fun WallpaperColors?.tint(): Color = this?.primaryColor?.toArgb()?.let(::Color) ?: Color.Unspecified
}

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
 * system is light, and light text needs a dark scrim and frost behind it.
 */
@Composable
internal fun glassDark(): Boolean = FtwTheme.colors.primary.luminance() > 0.5f
