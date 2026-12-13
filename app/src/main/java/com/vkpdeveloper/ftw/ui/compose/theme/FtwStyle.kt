package com.vkpdeveloper.ftw.ui.compose.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vkpdeveloper.ftw.data.Prefs

/**
 * The launcher's look. Paper (shown as Solid) is the flat black/white one;
 * Glass is see-through and lit. Ids stay as saved.
 */
enum class FtwStyle(val id: String, val displayName: String) {
    PAPER("paper", "Solid"),
    GLASS("glass", "Glass"),
    ;

    companion object {
        val DEFAULT = PAPER
        fun fromId(id: String?): FtwStyle = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * How much Glass blurs and frosts what is behind it. [level] runs 0 to 1: it
 * sets the window blur of the wallpaper behind open pages and sheets (where
 * the phone can blur), and the density of glass surfaces and page scrims.
 */
enum class GlassBlur(val id: String, val displayName: String, val level: Float) {
    OFF("off", "Off", 0f),
    LOW("low", "Low", 0.35f),
    MEDIUM("medium", "Medium", 0.65f),
    HIGH("high", "High", 1f),
    ;

    companion object {
        val DEFAULT = MEDIUM
        fun fromId(id: String?): GlassBlur = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Live style as snapshot state, so switching restyles every screen at once. */
object FtwStyleController {
    var selected by mutableStateOf(FtwStyle.DEFAULT)
        private set
    var blur by mutableStateOf(GlassBlur.DEFAULT)
        private set

    fun init(prefs: Prefs) {
        selected = FtwStyle.fromId(prefs.appStyle)
        blur = GlassBlur.fromId(prefs.glassBlur)
    }

    fun select(prefs: Prefs, style: FtwStyle) {
        prefs.appStyle = style.id
        selected = style
    }

    fun selectBlur(prefs: Prefs, value: GlassBlur) {
        prefs.glassBlur = value.id
        blur = value
    }
}

/** True while the Glass style is on. Paper code paths stay exactly as they were. */
val isGlass: Boolean
    @Composable get() = FtwStyleController.selected == FtwStyle.GLASS
