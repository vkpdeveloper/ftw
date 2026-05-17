package com.vkpdeveloper.ftw.ui.compose.privacy

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.dp

/**
 * Privacy mode hides money amounts behind a blur. The state lives at the
 * Settings screen level (since that's where amounts are shown) and is
 * provided to descendants via this CompositionLocal.
 *
 * Mirrors the original imperative implementation that used
 * `RenderEffect.createBlurEffect(18, 18, DECAL)` on each amount view, plus
 * 10dp horizontal / 4dp vertical padding so the blur halo has room to
 * fade out past the text bounds.
 */
val LocalPrivacyMode = compositionLocalOf { mutableStateOf(false) }

// Original imperative code used 18 pixels (not dp). On a typical xxhdpi
// device that is ≈ 6dp; on xhdpi ≈ 9dp. Using 8.dp gives a similar look
// to the legacy build across most densities.
private val PRIVACY_BLUR_RADIUS = 8.dp
private val PRIVACY_PADDING_H = 10.dp
private val PRIVACY_PADDING_V = 4.dp

/**
 * Apply privacy blur if privacy mode is on, with the same padding the
 * legacy launcher used so the blur halo fades smoothly past the text
 * bounds instead of being chopped off at a hard rectangle. No-op when
 * privacy is off.
 *
 * `BlurredEdgeTreatment.Unbounded` matches `Shader.TileMode.DECAL` from
 * the original `RenderEffect.createBlurEffect` — the blur extends past
 * the view's bounds and fades toward transparent rather than clamping
 * the edge color.
 */
fun Modifier.privacyBlur(enabled: Boolean): Modifier =
    if (enabled) {
        this
            .padding(horizontal = PRIVACY_PADDING_H, vertical = PRIVACY_PADDING_V)
            .blur(PRIVACY_BLUR_RADIUS, edgeTreatment = BlurredEdgeTreatment.Unbounded)
    } else {
        this
    }
