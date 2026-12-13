package com.vkpdeveloper.ftw.ui.compose.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.vkpdeveloper.ftw.data.Prefs

/**
 * The launcher-wide text color ("ink"). The background always stays pure
 * black/white — only the ink changes, so the typographic identity survives
 * any color choice. Each ink carries two hand-tuned bases: [bright] must be
 * legible on black (dark theme) and [deep] on white (light theme); the
 * remaining shades are derived as 80%/50% alphas in [FtwTheme], mirroring
 * how Paper (white/black) has always produced its Trans80/Trans50 variants.
 *
 * Persisted to Prefs as [id] and mirrored to `config.json` like the font.
 */
enum class FtwInk(val id: String, val displayName: String, val bright: Color, val deep: Color) {
    // Neutral / classic
    // Shown as White so it isn't confused with the Solid style; the id stays.
    PAPER("paper", "White", Color(0xFFFFFFFF), Color(0xFF000000)),
    BONE("bone", "Bone", Color(0xFFF0E6D6), Color(0xFF4A4036)),
    ASH("ash", "Ash", Color(0xFFC7D0D9), Color(0xFF3C4854)),
    // Warm
    ROSE("rose", "Rose", Color(0xFFF6A8BE), Color(0xFFB03A5E)),
    BLUSH("blush", "Blush", Color(0xFFFF7EB0), Color(0xFFC2185B)),
    AMBER("amber", "Amber", Color(0xFFFFC145), Color(0xFF8F5E00)),
    EMBER("ember", "Ember", Color(0xFFFF7A50), Color(0xFFB03A10)),
    SAND("sand", "Sand", Color(0xFFD6C08B), Color(0xFF6B5A33)),
    // Cool
    ICE("ice", "Ice", Color(0xFF9CD3EE), Color(0xFF1F5F80)),
    OCEAN("ocean", "Ocean", Color(0xFF7EAAF5), Color(0xFF2450A8)),
    MINT("mint", "Mint", Color(0xFF86E3AE), Color(0xFF1B7A4B)),
    MATRIX("matrix", "Matrix", Color(0xFF00FF66), Color(0xFF007A33)),
    LAVENDER("lavender", "Lavender", Color(0xFFC9B8F5), Color(0xFF5A48A8)),
    ORCHID("orchid", "Orchid", Color(0xFFCE7EE8), Color(0xFF8E24AA)),
    GOLD("gold", "Gold", Color(0xFFE5C158), Color(0xFF7D6608));

    companion object {
        val DEFAULT = PAPER
        fun fromId(id: String?): FtwInk = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Holds the live ink selection as Compose snapshot state. Every [FtwTheme]
 * reads [selected], so calling [select] retints the whole launcher in real
 * time — no activity recreate needed. Seed from Prefs at startup via [init].
 */
object FtwInkController {
    var selected by mutableStateOf(FtwInk.DEFAULT)
        private set

    fun init(prefs: Prefs) {
        selected = FtwInk.fromId(prefs.appInk)
    }

    fun select(prefs: Prefs, ink: FtwInk) {
        prefs.appInk = ink.id
        selected = ink
    }
}
