package com.vkpdeveloper.ftw.ui.compose.theme

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import kotlin.math.abs

/**
 * CalmOS's own text size, on top of the phone's: activities multiply the
 * phone's font scale by it (see MainActivity.attachBaseContext), so Large
 * text on the phone stays large here. A change in Settings applies at once:
 * [FtwTheme] redraws its text at the new size until the activity next starts
 * with it, so nothing has to restart.
 */
object FtwTextSize {
    /** Settings > Appearance > Text size, smallest first. [DEFAULT_INDEX] is the phone's own size. */
    val STEPS = listOf(
        Constants.TextSize.ONE,
        Constants.TextSize.TWO,
        Constants.TextSize.THREE,
        Constants.TextSize.FOUR,
        Constants.TextSize.FIVE,
        Constants.TextSize.SIX,
        Constants.TextSize.SEVEN,
    )
    const val DEFAULT_INDEX = 3

    private val NAMES = listOf("Smallest", "Smaller", "Small", "Default", "Large", "Larger", "Largest")

    /** Set once the size changes in this process; until then every screen already has the right one. */
    var live by mutableStateOf<Float?>(null)
        private set

    fun select(prefs: Prefs, scale: Float) {
        prefs.textSizeScale = scale
        live = scale
    }

    /** The step for a saved scale, or the nearest one. */
    fun indexOf(scale: Float): Int = STEPS.indices.minBy { abs(STEPS[it] - scale) }

    /** What TalkBack and the preview call a step. */
    fun name(index: Int): String = NAMES[index.coerceIn(NAMES.indices)]
}

/**
 * The density to draw with when the text size changed after this screen
 * started, or null when its configuration already has the right size.
 */
@Composable
internal fun liveTextDensity(): Density? {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val target = FtwTextSize.live?.let { context.applicationContext.resources.configuration.fontScale * it }
    return remember(context, configuration, target) {
        if (target == null || abs(configuration.fontScale - target) < 0.001f) null
        else Density(context.createConfigurationContext(Configuration(configuration).apply { fontScale = target }))
    }
}
