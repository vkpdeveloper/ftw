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

/**
 * Builds a [FontFamily] from a face that ships in one weight only. The same
 * file is registered for every weight so a Bold request still matches real
 * outlines; otherwise Compose would fake-bold it, which smears serifs and
 * pixel edges.
 */
private fun singleWeightFamily(resId: Int) = FontFamily(
    listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
        .map { Font(resId, it) },
)

private val InterFamily by lazy { variableFamily(R.font.inter) }
private val GeistFamily by lazy { variableFamily(R.font.geist) }
private val GeistMonoFamily by lazy { variableFamily(R.font.geist_mono) }
private val GeistSerifFamily by lazy { singleWeightFamily(R.font.geist_serif) }
private val GeistPixelFamily by lazy { singleWeightFamily(R.font.geist_pixel) }
private val GoogleSansFlexFamily by lazy { variableFamily(R.font.google_sans_flex) }
private val FigtreeFamily by lazy { variableFamily(R.font.figtree) }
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
    GEIST("geist", "Geist Sans"),
    GEIST_SERIF("geist_serif", "Geist Serif"),
    GEIST_MONO("geist_mono", "Geist Mono"),
    GEIST_PIXEL("geist_pixel", "Geist Pixel"),
    INTER("inter", "Inter"),
    FIGTREE("figtree", "Figtree"),
    GOOGLE_SANS_FLEX("google_sans_flex", "Google Sans Flex"),
    OUTFIT("outfit", "Outfit"),
    NUNITO("nunito", "Nunito"),
    FRAUNCES("fraunces", "Fraunces"),
    JETBRAINS_MONO("jetbrains_mono", "JetBrains Mono");

    val family: FontFamily
        get() = when (this) {
            SYSTEM -> FontFamily.SansSerif
            INTER -> InterFamily
            FIGTREE -> FigtreeFamily
            GOOGLE_SANS_FLEX -> GoogleSansFlexFamily
            GEIST -> GeistFamily
            GEIST_SERIF -> GeistSerifFamily
            GEIST_MONO -> GeistMonoFamily
            GEIST_PIXEL -> GeistPixelFamily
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
            // Friendly geometric sans, a little wide with open counters. Its
            // Light is already sturdy, so only a slight tighten and scale-down.
            FIGTREE -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.015).em, bodyTracking = 0.em, sizeScale = 0.99f,
            )
            // Subset to Latin with only the weight axis kept (opsz 18, width 100,
            // no rounding or slant). Rounded, open shapes; Medium-ish bold.
            GOOGLE_SANS_FLEX -> FontTuning(
                displayWeight = FontWeight.Normal, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.01).em, bodyTracking = 0.em, sizeScale = 1.00f,
            )
            // Geometric, large x-height. Light can look thin at body, so display
            // stays Light but tightened; body nudged to Medium-ish via SemiBold bold.
            GEIST -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.02).em, bodyTracking = (-0.005).em, sizeScale = 1.00f,
            )
            // Shares Geist Sans' metrics, so it keeps the same scale. Only one
            // weight exists, so every role uses it and contrast comes from size.
            GEIST_SERIF -> FontTuning(
                displayWeight = FontWeight.Normal, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.Normal,
                displayTracking = (-0.015).em, bodyTracking = 0.em, sizeScale = 1.00f,
            )
            // Every glyph is 600 units wide, wider than Sans on average, so it
            // shrinks a little. Regular body is crisp enough; no Medium needed.
            GEIST_MONO -> FontTuning(
                displayWeight = FontWeight.Light, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.SemiBold,
                displayTracking = (-0.03).em, bodyTracking = (-0.01).em, sizeScale = 0.92f,
            )
            // Single weight with a taller cap height. Tight tracking makes the
            // pixel cells touch, so letter-spacing stays at zero.
            GEIST_PIXEL -> FontTuning(
                displayWeight = FontWeight.Normal, bodyWeight = FontWeight.Normal, boldWeight = FontWeight.Normal,
                displayTracking = 0.em, bodyTracking = 0.em, sizeScale = 0.96f,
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
