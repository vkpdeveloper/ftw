package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * A minimal text field that matches the FTW visual language: thin
 * underline, primary text color, sans-serif font.
 */
@Composable
fun SimpleTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    singleLine: Boolean = true,
) {
    val colors = TextSelectionColors(
        handleColor = FtwTheme.colors.primary,
        backgroundColor = FtwTheme.colors.primaryTrans50,
    )
    CompositionLocalProvider(LocalTextSelectionColors provides colors) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(2.dp))
                .background(FtwTheme.colors.primaryShade)
                .padding(horizontal = 8.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = FtwTheme.typography.textSmall.copy(
                    color = FtwTheme.colors.primary,
                ),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(FtwTheme.colors.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    capitalization = capitalization,
                ),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { innerTextField ->
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        FtwText(
                            text = placeholder,
                            style = FtwTheme.typography.textSmall,
                            color = FtwTheme.colors.primaryTrans80,
                            alpha = 0.6f,
                        )
                    }
                    innerTextField()
                },
            )
        }
    }
}
