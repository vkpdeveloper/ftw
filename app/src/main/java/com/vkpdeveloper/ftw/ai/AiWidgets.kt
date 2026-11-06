package com.vkpdeveloper.ftw.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.screens.settings.cardColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** One line to type into, focused on open; the keyboard's action key sends. */
@Composable
internal fun SendField(value: String, hint: String, onValueChange: (String) -> Unit, onSend: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val style = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        textStyle = style,
        maxLines = 4,
        cursorBrush = SolidColor(FtwTheme.colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() }),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .clip(RoundedCornerShape(16.dp))
            .background(cardColor())
            .padding(16.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) FtwText(text = hint, style = style, color = dimColor())
                inner()
            }
        },
    )
}
