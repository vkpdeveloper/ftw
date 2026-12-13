package com.vkpdeveloper.ftw.ui.compose.theme

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Colors matching colors.xml
private val White = Color(0xFFFFFFFF)
private val WhiteTrans90 = Color(0xE6FFFFFF)
private val WhiteTrans80 = Color(0xCCFFFFFF)
private val WhiteTrans50 = Color(0x80FFFFFF)
private val WhiteInverse = Color(0xFF000000)
private val WhiteInverseTrans10 = Color(0x1A000000)
private val WhiteInverseTrans25 = Color(0x40000000)
private val WhiteInverseTrans50 = Color(0x80000000)
private val WhiteInverseTrans80 = Color(0xCC000000)
private val WhiteInverseTrans90 = Color(0xE6000000)

private val Black = Color(0xFF000000)
private val BlackTrans90 = Color(0xE6000000)
private val BlackTrans80 = Color(0xCC000000)
private val BlackTrans50 = Color(0x80000000)
private val BlackInverse = Color(0xFFFFFFFF)
private val BlackInverseTrans10 = Color(0x1AFFFFFF)
private val BlackInverseTrans25 = Color(0x40FFFFFF)
private val BlackInverseTrans50 = Color(0x80FFFFFF)
private val BlackInverseTrans80 = Color(0xCCFFFFFF)
private val BlackInverseTrans90 = Color(0xE6FFFFFF)

@Immutable
data class FtwColors(
    val primary: Color,
    val primaryInverse: Color,
    val primaryTextShadow: Color,
    val primaryTrans50: Color,
    val primaryTrans80: Color,
    val primaryInverseTrans50: Color,
    val primaryInverseTrans80: Color,
    val primaryInverseTrans90: Color,
    val primaryShade: Color,
    val primaryShadeDark: Color,
    val dialogShade: Color,
)

private val LightColors = FtwColors(
    primary = Black,
    primaryInverse = BlackInverse,
    primaryTextShadow = BlackInverseTrans50,
    primaryTrans50 = BlackTrans50,
    primaryTrans80 = BlackTrans80,
    primaryInverseTrans50 = BlackInverseTrans50,
    primaryInverseTrans80 = BlackInverseTrans80,
    primaryInverseTrans90 = BlackInverseTrans90,
    primaryShade = BlackInverseTrans10,
    primaryShadeDark = BlackInverseTrans25,
    dialogShade = BlackInverseTrans50,
)

private val DarkColors = FtwColors(
    primary = White,
    primaryInverse = WhiteInverse,
    primaryTextShadow = WhiteInverseTrans50,
    primaryTrans50 = WhiteTrans50,
    primaryTrans80 = WhiteTrans80,
    primaryInverseTrans50 = WhiteInverseTrans50,
    primaryInverseTrans80 = WhiteInverseTrans80,
    primaryInverseTrans90 = WhiteInverseTrans90,
    primaryShade = WhiteInverseTrans10,
    primaryShadeDark = WhiteInverseTrans25,
    dialogShade = WhiteInverseTrans50,
)

@Immutable
data class FtwDimens(
    val textLarge: Int,
    val textSmall: Int,
    val textMedium: Int,
    val timeSize: Int,
    val dateSize: Int,
    val appPaddingVertical: Dp,
    val homeAppPaddingVertical: Dp,
)

// Use xxhdpi as the default (most common density)
private val DefaultDimens = FtwDimens(
    textLarge = 30,
    textSmall = 18,
    textMedium = 20,
    timeSize = 66,
    dateSize = 18,
    appPaddingVertical = 12.dp,
    homeAppPaddingVertical = 10.dp,
)

@Immutable
data class FtwTypography(
    val textLarge: TextStyle,
    val textMedium: TextStyle,
    val textSmall: TextStyle,
    val textSmallBold: TextStyle,
    /** App names on home, Library and Notifications: the font's emphasis weight. */
    val appName: TextStyle,
    val timeText: TextStyle,
    val dateText: TextStyle,
)

val LocalFtwColors = staticCompositionLocalOf { LightColors }
val LocalFtwTypography = staticCompositionLocalOf {
    ftwTypography(LightColors, DefaultDimens, FtwFont.SYSTEM)
}
val LocalFtwDimens = staticCompositionLocalOf { DefaultDimens }

private const val APP_NAME_SIZE = 26

private fun ftwTypography(colors: FtwColors, dimens: FtwDimens, font: FtwFont): FtwTypography {
    val family = font.family
    val t = font.tuning
    fun size(base: Int) = (base * t.sizeScale).sp
    return FtwTypography(
        textLarge = TextStyle(
            fontFamily = family,
            fontWeight = t.displayWeight,
            fontSize = size(dimens.textLarge),
            letterSpacing = t.displayTracking,
            color = colors.primary,
        ),
        textMedium = TextStyle(
            fontFamily = family,
            fontWeight = t.bodyWeight,
            fontSize = size(dimens.textMedium),
            letterSpacing = t.bodyTracking,
            color = colors.primary,
        ),
        textSmall = TextStyle(
            fontFamily = family,
            fontWeight = t.bodyWeight,
            fontSize = size(dimens.textSmall),
            letterSpacing = t.bodyTracking,
            color = colors.primary,
        ),
        textSmallBold = TextStyle(
            fontFamily = family,
            fontWeight = t.boldWeight,
            fontSize = size(dimens.textSmall),
            letterSpacing = t.bodyTracking,
            color = colors.primary,
        ),
        appName = TextStyle(
            fontFamily = family,
            fontWeight = t.boldWeight,
            fontSize = size(APP_NAME_SIZE),
            letterSpacing = t.bodyTracking,
            color = colors.primary,
        ),
        timeText = TextStyle(
            fontFamily = family,
            fontWeight = t.displayWeight,
            fontSize = size(dimens.timeSize),
            letterSpacing = t.displayTracking,
            color = colors.primary,
        ),
        dateText = TextStyle(
            fontFamily = family,
            fontWeight = t.bodyWeight,
            fontSize = size(dimens.dateSize),
            letterSpacing = t.bodyTracking,
            color = colors.primary,
        ),
    )
}

object FtwTheme {
    val colors: FtwColors
        @Composable get() = LocalFtwColors.current
    val typography: FtwTypography
        @Composable get() = LocalFtwTypography.current
    val dimens: FtwDimens
        @Composable get() = LocalFtwDimens.current
}

/**
 * Retints the black/white baseline with the chosen ink. Only the primary
 * (text) side changes — inverse/shade fields stay neutral so backgrounds
 * remain pure black/white regardless of ink.
 */
private fun FtwColors.withInk(ink: Color): FtwColors = copy(
    primary = ink,
    primaryTrans50 = ink.copy(alpha = 0.5f),
    primaryTrans80 = ink.copy(alpha = 0.8f),
)

@Composable
fun FtwTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val ink = FtwInkController.selected
    val colors = if (darkTheme) DarkColors.withInk(ink.bright) else LightColors.withInk(ink.deep)
    val dimens = DefaultDimens
    val typography = ftwTypography(colors, dimens, FtwFontController.selected)

    val textDensity = liveTextDensity()

    CompositionLocalProvider(
        LocalFtwColors provides colors,
        LocalFtwTypography provides typography,
        LocalFtwDimens provides dimens,
        LocalDensity provides (textDensity ?: LocalDensity.current),
        content = content,
    )
}
