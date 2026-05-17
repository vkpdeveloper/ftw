package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun AppHideMenu(
    app: SearchResult.App,
    flag: Int,
    onDelete: (AppModel) -> Unit,
    onRename: (AppModel, String) -> Unit,
    onHide: (AppModel, Int) -> Unit,
    onInfo: (AppModel) -> Unit,
    onClose: () -> Unit,
    position: Int,
) {
    val context = LocalContext.current
    val appModel = remember(app) {
        AppModel(
            appLabel = app.appLabel,
            key = null,
            appPackage = app.appPackage,
            activityClassName = app.activityClassName,
            isNew = false,
            user = app.user
        )
    }
    val isSystem = remember(app.appPackage) { context.isSystemApp(app.appPackage) }
    val hideText = if (flag == Constants.FLAG_HIDDEN_APPS) "SHOW" else "HIDE"

    var showRename by remember { mutableStateOf(false) }
    var renameText by remember {
        mutableStateOf(
            TextFieldValue(
                text = app.appLabel,
                selection = androidx.compose.ui.text.TextRange(app.appLabel.length),
            )
        )
    }
    val focusRequester = remember { FocusRequester() }

    if (!showRename) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(FtwTheme.colors.primaryShadeDark)
                .padding(vertical = 1.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MenuButton(
                text = "DELETE",
                alpha = if (isSystem) 0.5f else 1f,
                onClick = { onDelete(appModel) },
            )
            if (flag != Constants.FLAG_HIDDEN_APPS) {
                MenuButton(text = "RENAME", onClick = { showRename = true })
            }
            MenuButton(text = hideText, onClick = { onHide(appModel, position) })
            MenuButton(text = "INFO", onClick = { onInfo(appModel) })
            MenuButton(text = "CLOSE", onClick = onClose)
        }
    } else {
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = renameText,
                onValueChange = { if (it.text.length <= 30) renameText = it },
                singleLine = true,
                textStyle = FtwTheme.typography.textLarge.copy(color = FtwTheme.colors.primary),
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = {
                    val label = renameText.text.trim()
                    if (label.isNotBlank()) onRename(appModel, label)
                    onClose()
                }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
            )
            MenuButton(text = "RENAME", onClick = {
                val label = renameText.text.trim()
                if (label.isNotBlank()) onRename(appModel, label)
                onClose()
            })
            MenuButton(text = "CLOSE", onClick = onClose)
        }
    }
}

@Composable
private fun MenuButton(
    text: String,
    alpha: Float = 1f,
    onClick: () -> Unit,
) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall.copy(fontSize = 12.sp),
        alpha = alpha,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    )
}
