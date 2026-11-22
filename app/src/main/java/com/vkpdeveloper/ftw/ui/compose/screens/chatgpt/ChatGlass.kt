package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.vkpdeveloper.ftw.ui.compose.glass.GlassScaffold
import com.vkpdeveloper.ftw.ui.compose.glass.LocalInGlassScaffold
import com.vkpdeveloper.ftw.ui.compose.glass.glassDark
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

/**
 * Chat in Glass: the wallpaper shows behind it, dimmed for reading, unless a
 * host (home, search) already put a scaffold behind it. Paper passes straight through.
 */
@Composable
internal fun ChatGlassRoot(content: @Composable () -> Unit) {
    if (isGlass && !LocalInGlassScaffold.current) {
        GlassScaffold(Modifier.fillMaxSize(), reading = true) { content() }
    } else {
        content()
    }
}

/**
 * Glass tint for chat surfaces. [lighter] is for the user's bubbles and a
 * focused composer; [pressed] brightens a control while a finger is on it.
 */
@Composable
internal fun chatGlassTint(lighter: Boolean = false, pressed: Boolean = false): Color {
    // Glass follows ink, not the system theme (see glassDark).
    val dark = glassDark()
    val alpha = when {
        dark -> 0.08f + (if (lighter) 0.08f else 0f) + (if (pressed) 0.08f else 0f)
        else -> 0.38f + (if (lighter) 0.22f else 0f) + (if (pressed) 0.15f else 0f)
    }
    val target = Color.White.copy(alpha = alpha)
    val tint by animateColorAsState(target, tween(160), label = "chatGlassTint")
    return tint
}

@Composable
internal fun pressedTint(source: InteractionSource, lighter: Boolean = false): Color {
    val pressed by source.collectIsPressedAsState()
    return chatGlassTint(lighter = lighter, pressed = pressed)
}
