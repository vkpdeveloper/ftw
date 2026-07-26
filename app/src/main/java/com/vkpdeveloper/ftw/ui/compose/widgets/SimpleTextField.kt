package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * A minimal text field that matches the FTW visual language: thin
 * underline, primary text color, sans-serif font.
 *
 * Uses [TextFieldValue] internally so the cursor stays where the user
 * left it (and ends up at the end when external state resets the value).
 * Without this, backspace can fail at the end of the text after the
 * parent triggers a recomposition with the same string.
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
    /** Set to e.g. [ImeAction.Done] together with [onImeAction] for inline editors. */
    imeAction: ImeAction = ImeAction.Default,
    /** Invoked when the IME action key is pressed. */
    onImeAction: (() -> Unit)? = null,
    /** Pass a requester to focus the field (and raise the keyboard) on open. */
    focusRequester: FocusRequester? = null,
    /** Reports the inner field's focus, not the decoration Box's. */
    onFocusChanged: ((Boolean) -> Unit)? = null,
) {
    var tfv by remember {
        mutableStateOf(TextFieldValue(text = value, selection = TextRange(value.length)))
    }
    // Sync external value → local TFV when the parent changes the text
    // (e.g. clears the field). Keep cursor at end.
    LaunchedEffect(value) {
        if (tfv.text != value) {
            tfv = TextFieldValue(text = value, selection = TextRange(value.length))
        }
    }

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
                value = tfv,
                onValueChange = { newValue ->
                    tfv = newValue
                    if (newValue.text != value) onValueChange(newValue.text)
                },
                singleLine = singleLine,
                textStyle = FtwTheme.typography.textSmall.copy(
                    color = FtwTheme.colors.primary,
                ),
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    capitalization = capitalization,
                    imeAction = imeAction,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onImeAction?.invoke() },
                    onGo = { onImeAction?.invoke() },
                    onSend = { onImeAction?.invoke() },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                    .then(
                        onFocusChanged?.let { callback ->
                            Modifier.onFocusChanged { callback(it.isFocused) }
                        } ?: Modifier
                    ),
                decorationBox = { innerTextField ->
                    if (tfv.text.isEmpty() && placeholder.isNotEmpty()) {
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
