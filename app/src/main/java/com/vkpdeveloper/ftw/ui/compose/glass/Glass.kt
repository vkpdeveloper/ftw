package com.vkpdeveloper.ftw.ui.compose.glass

import android.animation.ValueAnimator
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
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
import androidx.core.animation.doOnEnd
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import java.util.function.Consumer
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Glass for the Glass style. The launcher window shows the phone's own
 * wallpaper (MainActivity sets FLAG_SHOW_WALLPAPER). That is another window,
 * so Compose cannot sample or blur it. Instead:
 * - [GlassScaffold] lays a scrim over it, denser on bright wallpapers, so text
 *   on the wallpaper stays legible without shadows;
 * - while a page or sheet is open, [BlurWallpaper] asks the window to blur the
 *   wallpaper behind it (API 31+, when the phone allows it, see [followGlassBlur]);
 *   home itself stays sharp, like iOS;
 * - [Modifier.glass] surfaces are a frost with a hint of the wallpaper's colour
 *   and a light rim.
 * The Blur setting ([FtwStyleController.blur]) scales all three. Nothing animates on its own.
 */
val LocalInGlassScaffold = staticCompositionLocalOf { false }

/**
 * Root for a Glass screen. [reading] is for pages of text (chat, setup),
 * which dim the wallpaper further so long lines stay easy to read.
 * [blur] blurs the wallpaper behind this screen while it shows; home passes
 * false and asks for blur itself only while a page or sheet is open.
 */
@Composable
fun GlassScaffold(
    modifier: Modifier = Modifier,
    reading: Boolean = false,
    blur: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    BlurWallpaper(blur)
    val dark = glassDark()
    val clash = wallpaperClash(dark)
    val home = lerpFloat(0.2f, 0.6f, clash)
    val target = when {
        reading -> maxOf(lerpFloat(0.55f, 0.8f, clash), pageScrim(home))
        GlassBackdrop.blurWanted -> pageScrim(home)
        else -> home
    }
    val alpha by animateFloatAsState(target, tween(220), label = "glassScrim")
    val base = if (dark) Color.Black else Color.White
    Box(modifier.drawBehind { drawRect(base.copy(alpha = alpha)) }) {
        CompositionLocalProvider(LocalInGlassScaffold provides true) { content() }
    }
}

/**
 * How much the wallpaper fights the ink, 0 to 1: light text on a bright
 * wallpaper, or dark text on a dark one, is a strong clash. Unknown sits in between.
 */
@Composable
private fun wallpaperClash(dark: Boolean): Float {
    val brightness = WallpaperTint.brightness
    return when {
        brightness.isNaN() -> 0.5f
        dark -> brightness
        else -> 1f - brightness
    }
}

/**
 * Scrim behind an open page: [home]'s scrim plus more with a higher Blur
 * setting. Without a real blur behind (old phone, battery saver, Blur off)
 * the scrim alone has to calm the wallpaper, so it is denser, and never under
 * [MIN_UNBLURRED_PAGE_SCRIM], or white text can sit on a bright photo.
 */
private fun pageScrim(home: Float): Float {
    val level = FtwStyleController.blur.level
    val extra = if (GlassBackdrop.blurring) 0.15f + 0.25f * level else 0.25f + 0.35f * level
    val scrim = home + (0.9f - home) * extra
    return if (GlassBackdrop.blurring) scrim else maxOf(scrim, MIN_UNBLURRED_PAGE_SCRIM)
}

private const val MIN_UNBLURRED_PAGE_SCRIM = 0.5f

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
    // Dense enough that text reads on any wallpaper: more with a higher Blur
    // setting, and more where the wallpaper fights the ink.
    val level = FtwStyleController.blur.level
    val clash = wallpaperClash(dark)
    val density = (if (dark) lerpFloat(0.66f, 0.86f, level) else lerpFloat(0.7f, 0.9f, level)) + 0.08f * clash
    val frost = hue.copy(alpha = density.coerceAtMost(0.95f))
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
 * The wallpaper's main colour, so glass picks up a hint of it, and how bright
 * the wallpaper is, for the scrim. Read through [WallpaperColors] (API 27+),
 * which needs no permission, unlike the bitmap.
 */
object WallpaperTint {
    var color by mutableStateOf(Color.Unspecified)
        private set

    /** 0 (dark) to 1 (bright), or NaN when unknown. */
    var brightness by mutableFloatStateOf(Float.NaN)
        private set
    private var started = false

    fun start(context: Context) {
        if (started || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
        started = true
        val manager = WallpaperManager.getInstance(context.applicationContext)
        manager.addOnColorsChangedListener({ colors, which ->
            if (which and WallpaperManager.FLAG_SYSTEM != 0) read(colors)
        }, Handler(Looper.getMainLooper()))
        // A binder call: kept off the main thread at launch.
        thread(name = "wallpaper-tint") { read(manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)) }
    }

    @RequiresApi(Build.VERSION_CODES.O_MR1)
    private fun read(colors: WallpaperColors?) {
        color = colors?.primaryColor?.toArgb()?.let(::Color) ?: Color.Unspecified
        brightness = colors?.brightness() ?: Float.NaN
    }

    /**
     * The primary colour alone says little: on most wallpapers it is the
     * deepest colour, even with large bright areas. Android's own hints read
     * the whole image (API 31+); older phones average the main colours.
     */
    @RequiresApi(Build.VERSION_CODES.O_MR1)
    private fun WallpaperColors.brightness(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hints = colorHints
            return when {
                hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0 -> 1f
                hints and WallpaperColors.HINT_SUPPORTS_DARK_THEME == 0 -> 0.7f
                // Dark overall, but such wallpapers often still have a bright band.
                else -> 0.3f
            }
        }
        val main = listOfNotNull(primaryColor, secondaryColor, tertiaryColor)
        return (main.map { Color(it.toArgb()).luminance() }.average().toFloat() * 2f).coerceIn(0f, 1f)
    }
}

/**
 * Who wants the wallpaper blurred right now, and whether the phone is
 * blurring it. Shared by every launcher window.
 */
object GlassBackdrop {
    private var holders by mutableIntStateOf(0)

    /** A page or sheet is open over the wallpaper. */
    val blurWanted: Boolean get() = holders > 0

    /** The window is really blurring the wallpaper (API 31+, allowed, Blur not off). */
    var blurring by mutableStateOf(false)
        internal set

    internal fun hold() { holders++ }
    internal fun release() { holders-- }
}

/** Blurs the wallpaper behind the launcher while composed with [active] true. */
@Composable
fun BlurWallpaper(active: Boolean = true) {
    DisposableEffect(active) {
        if (active) GlassBackdrop.hold()
        onDispose { if (active) GlassBackdrop.release() }
    }
}

/** The window blur at the highest Blur setting. */
private val MAX_BLUR = 40.dp

/**
 * Keeps this activity's window blurring the wallpaper behind it while Glass
 * is on and a page or sheet wants it ([GlassBackdrop]). Needs API 31+ and
 * cross-window blur allowed: battery saver and some phones turn it off, and
 * the listener catches that live. The radius eases in and out. A plain
 * ValueAnimator, as this runs outside Compose, with no frame clock.
 */
fun ComponentActivity.followGlassBlur() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val windowManager = getSystemService(WindowManager::class.java)
    var allowed by mutableStateOf(windowManager.isCrossWindowBlurEnabled)
    val listener = Consumer<Boolean> { allowed = it }
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onCreate(owner: LifecycleOwner) = windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener)
        override fun onDestroy(owner: LifecycleOwner) = windowManager.removeCrossWindowBlurEnabledListener(listener)
    })
    val maxPx = MAX_BLUR.value * resources.displayMetrics.density
    var radius = 0
    var animator: ValueAnimator? = null
    lifecycleScope.launch {
        snapshotFlow {
            val on = allowed && FtwStyleController.selected == FtwStyle.GLASS && GlassBackdrop.blurWanted
            if (on) (FtwStyleController.blur.level * maxPx).toInt() else 0
        }.distinctUntilChanged().collect { target ->
            GlassBackdrop.blurring = target > 0
            animator?.cancel()
            if (target > 0) window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            animator = ValueAnimator.ofInt(radius, target).apply {
                duration = 220
                addUpdateListener {
                    radius = it.animatedValue as Int
                    window.attributes = window.attributes.apply { blurBehindRadius = radius }
                }
                // Also runs on cancel, so only a finished ease out clears the flag.
                doOnEnd { if (target == 0 && radius == 0) window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND) }
                start()
            }
        }
    }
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
 * Dark wins when the ink contrasts more with black than with white, which is
 * above about 0.18 luminance: pale inks like Ocean or Ember sit near 0.35.
 */
@Composable
internal fun glassDark(): Boolean = FtwTheme.colors.primary.luminance() > 0.18f
