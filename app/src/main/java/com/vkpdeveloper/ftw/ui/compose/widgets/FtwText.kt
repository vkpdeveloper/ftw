package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import androidx.compose.material3.Text as M3Text

/**
 * Standard FTW text element. Mirrors the TextDefault style shadow:
 *  - shadowColor = ?attr/primaryTextShadowColor
 *  - shadowDx = 0, shadowDy = 2, shadowRadius = 4
 *
 * The shadow is drawn so the text remains legible against any wallpaper.
 */
@Composable
fun FtwText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = FtwTheme.typography.textSmall,
    color: Color = FtwTheme.colors.primary,
    alpha: Float = 1f,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    /**
     * Reports the resolved line metrics. Needed by callers that decorate text
     * with their own drawing (e.g. the animated task strike-through, which has
     * to know where each line starts and ends).
     */
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val shadow = androidx.compose.ui.graphics.Shadow(
        color = FtwTheme.colors.primaryTextShadow,
        offset = androidx.compose.ui.geometry.Offset(0f, 2f),
        blurRadius = 4f,
    )
    val finalStyle = style.copy(
        color = color,
        shadow = shadow,
        textAlign = textAlign ?: style.textAlign,
    )
    M3Text(
        text = text,
        modifier = modifier.alpha(alpha),
        style = finalStyle,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = onTextLayout,
    )
}
