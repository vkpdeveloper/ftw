package com.vkpdeveloper.ftw.ui.compose.theme

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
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
    val timeText: TextStyle,
    val dateText: TextStyle,
)

val LocalFtwColors = staticCompositionLocalOf { LightColors }
val LocalFtwTypography = staticCompositionLocalOf {
    ftwTypography(LightColors, DefaultDimens)
}
val LocalFtwDimens = staticCompositionLocalOf { DefaultDimens }

private fun ftwTypography(colors: FtwColors, dimens: FtwDimens) = FtwTypography(
    textLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = dimens.textLarge.sp,
        color = colors.primary,
    ),
    textMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = dimens.textMedium.sp,
        color = colors.primary,
    ),
    textSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = dimens.textSmall.sp,
        color = colors.primary,
    ),
    textSmallBold = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = dimens.textSmall.sp,
        color = colors.primary,
    ),
    timeText = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = dimens.timeSize.sp,
        color = colors.primary,
    ),
    dateText = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = dimens.dateSize.sp,
        color = colors.primary,
    ),
)

object FtwTheme {
    val colors: FtwColors
        @Composable get() = LocalFtwColors.current
    val typography: FtwTypography
        @Composable get() = LocalFtwTypography.current
    val dimens: FtwDimens
        @Composable get() = LocalFtwDimens.current
}

@Composable
fun FtwTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    val dimens = DefaultDimens
    val typography = ftwTypography(colors, dimens)

    CompositionLocalProvider(
        LocalFtwColors provides colors,
        LocalFtwTypography provides typography,
        LocalFtwDimens provides dimens,
        content = content,
    )
}
