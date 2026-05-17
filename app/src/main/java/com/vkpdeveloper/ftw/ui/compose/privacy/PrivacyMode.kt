package com.vkpdeveloper.ftw.ui.compose.privacy

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.dp

/**
 * Privacy mode hides money amounts behind a blur. The state lives at the
 * Settings screen level (since that's where amounts are shown) and is
 * provided to descendants via this CompositionLocal.
 *
 * Mirrors the original imperative implementation that used
 * `RenderEffect.createBlurEffect(18, 18, DECAL)` on each amount view.
 */
val LocalPrivacyMode = compositionLocalOf { mutableStateOf(false) }

private val PRIVACY_BLUR_RADIUS = 12.dp

/**
 * Apply privacy blur if privacy mode is on. No-op otherwise.
 * Use this on any composable that displays a money amount or percent.
 */
fun Modifier.privacyBlur(enabled: Boolean): Modifier =
    if (enabled) this.blur(PRIVACY_BLUR_RADIUS) else this
