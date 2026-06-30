package com.vkpdeveloper.ftw.ui.compose.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Builds a [FontFamily] from a single variable-weight `.ttf` in `res/font`.
 * The `wght` axis is driven explicitly per weight so Light/Medium/Bold render
 * from real outlines instead of synthetic faux-bolding (API 26+; below that the
 * default instance is used).
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variableFamily(resId: Int) = FontFamily(
    Font(resId, FontWeight.Light, variationSettings = FontVariation.Settings(FontVariation.weight(300))),
    Font(resId, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(resId, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(resId, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(resId, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
)

private val InterFamily by lazy { variableFamily(R.font.inter) }
private val GeistFamily by lazy { variableFamily(R.font.geist) }
private val OutfitFamily by lazy { variableFamily(R.font.outfit) }
private val NunitoFamily by lazy { variableFamily(R.font.nunito) }
private val FrauncesFamily by lazy { variableFamily(R.font.fraunces) }
private val JetBrainsMonoFamily by lazy { variableFamily(R.font.jetbrains_mono) }

/**
 * Per-font visual calibration. Same weight/size renders very differently across
 * these families (Geist Light reads thin, Fraunces is a high-contrast serif that
 * needs more body weight, JetBrains Mono is wide and must shrink to fit), so each
 * font carries its own tuning that [ftwTypography] applies.
 *
 *  - [displayWeight] → big display text (app list rows, clock).
 *  - [bodyWeight]    → medium/small body text and the date.
 *  - [boldWeight]    → emphasised labels/values.
 *  - [displayTracking]/[bodyTracking] → letter-spacing in `em`.
 *  - [sizeScale]     → multiplies every size so optically-large or wide faces
 *                      sit at the same visual weight as the system default.
 */
data class FontTuning(
    val displayWeight: FontWeight,
    val bodyWeight: FontWeight,
    val boldWeight: FontWeight,
    val displayTracking: TextUnit,
    val bodyTracking: TextUnit,
    val sizeScale: Float,
)

/**
 * The launcher-wide typeface choice. Persisted to Prefs as [id] and mirrored to
 * `config.json` so it survives backup/restore and syncs across the FTW root.
 */
enum class FtwFont(val id: String, val displayName: String) {
    SYSTEM("system", "System Default"),
    INTER("inter", "Inter"),
    GEIST("geist", "Geist"),
    OUTFIT("outfit", "Outfit"),
    NUNITO("nunito", "Nunito"),
    FRAUNCES("fraunces", "Fraunces"),
    JETBRAINS_MONO("jetbrains_mono", "JetBrains Mono");

    val family: FontFamily
        get() = when (this) {
            SYSTEM -> FontFamily.SansSerif
            INTER -> InterFamily
            GEIST -> GeistFamily
            OUTFIT -> OutfitFamily
            NUNITO -> NunitoFamily
            FRAUNCES -> FrauncesFamily
            JETBRAINS_MONO -> JetBrainsMonoFamily
        }

    val tuning: FontTuning
        get() = when (this) {
            // Baseline: the original look (Light display, Normal body, Bold).
            SYSTEM -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.Bold,
                displayTracking = 0.em, bodyTracking = 0.em, sizeScale = 1.00f,
            )
            // UI workhorse. Display benefits from tighter tracking; SemiBold reads
            // cleaner than Inter's heavy Bold.
            INTER -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.02).em, bodyTracking = 0.em, sizeScale = 0.99f,
            )
            // Geometric, large x-height. Light can look thin at body, so display
            // stays Light but tightened; body nudged to Medium-ish via SemiBold bold.
            GEIST -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.02).em, bodyTracking = (-0.005).em, sizeScale = 1.00f,
            )
            // Even, slightly wide geometric. Runs optically large → scale down.
            OUTFIT -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.01).em, bodyTracking = 0.em, sizeScale = 0.98f,
            )
            // Rounded, low-contrast face — Regular reads thin/washed at small
            // sizes (e.g. settings descriptions), so body sits at Medium. Tall
            // x-height → scale down a touch.
            NUNITO -> FontTuning(
                displayWeight = FontWeight.Normal, bodyWeight = FontWeight.Medium, boldWeight = FontWeight.Bold,
                displayTracking = 0.em, bodyTracking = 0.em, sizeScale = 0.97f,
            )
            // High-contrast serif, small x-height. Body needs Medium for legibility
            // at small sizes; scale up slightly to match the sans-serifs.
            FRAUNCES -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Medium, boldWeight = FontWeight.Bold,
                displayTracking = 0.em, bodyTracking = 0.em, sizeScale = 1.03f,
            )
            // Monospaced and wide. Tighten tracking and shrink so the clock and rows
            // don't overflow; body Medium keeps thin glyphs readable.
            JETBRAINS_MONO -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Medium, boldWeight = FontWeight.Bold,
                displayTracking = (-0.02).em, bodyTracking = (-0.01).em, sizeScale = 0.90f,
            )
        }

    companion object {
        val DEFAULT = SYSTEM
        fun fromId(id: String?): FtwFont = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Holds the live font selection as Compose snapshot state. Every [FtwTheme]
 * reads [selected], so calling [select] recomposes the whole launcher in real
 * time — no activity recreate needed. Seed it from Prefs once at startup via
 * [init] (so a config.json refresh + activity recreate picks up the new value).
 */
object FtwFontController {
    var selected by mutableStateOf(FtwFont.DEFAULT)
        private set

    fun init(prefs: Prefs) {
        selected = FtwFont.fromId(prefs.appFont)
    }

    fun select(prefs: Prefs, font: FtwFont) {
        prefs.appFont = font.id
        selected = font
    }
}
