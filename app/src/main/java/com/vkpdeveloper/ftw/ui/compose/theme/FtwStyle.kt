package com.vkpdeveloper.ftw.ui.compose.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vkpdeveloper.ftw.data.Prefs

/** The launcher's look. Paper is the flat black/white one; Glass is see-through and lit. */
enum class FtwStyle(val id: String, val displayName: String) {
    PAPER("paper", "Paper"),
    GLASS("glass", "Glass"),
    ;

    companion object {
        val DEFAULT = PAPER
        fun fromId(id: String?): FtwStyle = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Live style as snapshot state, so switching restyles every screen at once. */
object FtwStyleController {
    var selected by mutableStateOf(FtwStyle.DEFAULT)
        private set

    fun init(prefs: Prefs) {
        selected = FtwStyle.fromId(prefs.appStyle)
    }

    fun select(prefs: Prefs, style: FtwStyle) {
        prefs.appStyle = style.id
        selected = style
    }
}

/** True while the Glass style is on. Paper code paths stay exactly as they were. */
val isGlass: Boolean
    @Composable get() = FtwStyleController.selected == FtwStyle.GLASS
