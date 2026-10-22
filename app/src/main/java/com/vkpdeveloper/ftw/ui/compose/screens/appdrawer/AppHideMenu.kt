package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.view.Gravity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.isSystemApp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun AppHideMenu(
    app: SearchResult.App,
    onDelete: (AppModel) -> Unit,
    onRename: (AppModel, String) -> Unit,
    onInfo: (AppModel) -> Unit,
    onSetAlias: (AppModel, List<String>) -> Unit,
    onClose: () -> Unit,
    menuHeight: Dp? = null,
    appLabelGravity: Int = Gravity.START,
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

    var showRename by remember { mutableStateOf(false) }
    var showAlias by remember { mutableStateOf(false) }
    var renameText by remember {
        mutableStateOf(
            TextFieldValue(
                text = app.appLabel,
                selection = androidx.compose.ui.text.TextRange(app.appLabel.length),
            )
        )
    }
    val initialAliases = remember(app.appPackage) {
        AppAliasController.aliasesFor(app.appPackage).joinToString(", ")
    }
    var aliasText by remember {
        mutableStateOf(
            TextFieldValue(
                text = initialAliases,
                selection = androidx.compose.ui.text.TextRange(initialAliases.length),
            )
        )
    }
    val focusRequester = remember { FocusRequester() }

    fun commitAliases() {
        val aliases = aliasText.text.split(",").map { it.trim() }.filter { it.isNotBlank() }
        onSetAlias(appModel, aliases)
        onClose()
    }

    if (showAlias) {
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = aliasText,
                onValueChange = { aliasText = it },
                singleLine = true,
                textStyle = FtwTheme.typography.textLarge.copy(color = FtwTheme.colors.primary),
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                decorationBox = { inner ->
                    if (aliasText.text.isEmpty()) {
                        FtwText(
                            text = "aliases, comma-separated",
                            style = FtwTheme.typography.textLarge.copy(
                                color = FtwTheme.colors.primary.copy(alpha = 0.4f),
                            ),
                            maxLines = 1,
                        )
                    }
                    inner()
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { commitAliases() }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
            )
            MenuButton(
                text = "SAVE",
                iconRes = R.drawable.ic_check,
                stretch = false,
                onClick = { commitAliases() },
            )
            MenuButton(
                text = "CLOSE",
                iconRes = R.drawable.ic_close,
                stretch = false,
                onClick = onClose,
            )
        }
    } else if (!showRename) {
        // The label stays exactly where the row drew it, so the user can still
        // see which app they pressed; the actions open out underneath instead
        // of replacing it. Tapping the label again closes the menu.
        val visibleState = remember { MutableTransitionState(false).apply { targetState = true } }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(FtwTheme.colors.primaryShadeDark),
        ) {
            FtwText(
                text = app.appLabel,
                style = FtwTheme.typography.textLarge,
                textAlign = when (appLabelGravity) {
                    Gravity.END, Gravity.RIGHT -> TextAlign.End
                    Gravity.CENTER, Gravity.CENTER_HORIZONTAL -> TextAlign.Center
                    else -> TextAlign.Start
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClose)
                    .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical),
            )
            AnimatedVisibility(
                visibleState = visibleState,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) +
                    fadeIn(tween(180, delayMillis = 40)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(100)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MenuButton(
                        text = "UNINSTALL",
                        iconRes = R.drawable.ic_delete,
                        alpha = if (isSystem) 0.5f else 1f,
                        onClick = { onDelete(appModel) },
                    )
                    MenuButton(
                        text = "RENAME",
                        iconRes = R.drawable.ic_rename,
                        onClick = { showRename = true },
                    )
                    MenuButton(
                        text = "ALIAS",
                        iconRes = R.drawable.ic_search,
                        onClick = { showAlias = true },
                    )
                    MenuButton(
                        text = "INFO",
                        iconRes = R.drawable.ic_info,
                        onClick = { onInfo(appModel) },
                    )
                    MenuButton(
                        text = "CLOSE",
                        iconRes = R.drawable.ic_close,
                        onClick = onClose,
                    )
                }
            }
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
            MenuButton(
                text = "RENAME",
                iconRes = R.drawable.ic_check,
                stretch = false,
                onClick = {
                    val label = renameText.text.trim()
                    if (label.isNotBlank()) onRename(appModel, label)
                    onClose()
                },
            )
            MenuButton(
                text = "CLOSE",
                iconRes = R.drawable.ic_close,
                stretch = false,
                onClick = onClose,
            )
        }
    }
}

@Composable
private fun RowScope.MenuButton(
    text: String,
    @DrawableRes iconRes: Int,
    alpha: Float = 1f,
    stretch: Boolean = true,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .then(if (stretch) Modifier.weight(1f) else Modifier.padding(start = 12.dp))
            .clickable(onClick = onClick)
            .alpha(alpha)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = FtwTheme.colors.primary,
            modifier = Modifier.size(20.dp),
        )
        FtwText(
            text = text,
            style = FtwTheme.typography.textSmall.copy(fontSize = 11.sp),
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
