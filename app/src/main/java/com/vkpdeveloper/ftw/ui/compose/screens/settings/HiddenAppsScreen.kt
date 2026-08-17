package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Process
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.hiddenapps.HiddenAppOpenGate
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppRow
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField
import kotlinx.coroutines.delay

private enum class HiddenAppOpenStage {
    APPS,
    NAME,
    REASON,
    COUNTDOWN,
}

@Composable
fun HiddenAppsScreen(
    apps: List<AppModel>?,
    appLabelGravity: Int,
    onOpenApp: (AppModel, String, String) -> Boolean,
) {
    var stage by remember { mutableStateOf(HiddenAppOpenStage.APPS) }
    var selectedApp by remember { mutableStateOf<AppModel?>(null) }
    var typedName by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var openFailed by remember { mutableStateOf(false) }

    val closeDialog = {
        selectedApp = null
        typedName = ""
        reason = ""
        stage = HiddenAppOpenStage.APPS
    }

    Box(modifier = Modifier.fillMaxSize()) {
        HiddenAppsList(
            apps = apps,
            appLabelGravity = appLabelGravity,
            openFailed = openFailed,
            onAppClick = { app ->
                selectedApp = app
                typedName = ""
                reason = ""
                openFailed = false
                stage = HiddenAppOpenStage.NAME
            },
        )

        val app = selectedApp
        if (app != null) {
            when (stage) {
                HiddenAppOpenStage.APPS -> Unit
                HiddenAppOpenStage.NAME -> HiddenAppNameDialog(
                    app = app,
                    typedName = typedName,
                    onTypedNameChange = { typedName = it },
                    onDismiss = closeDialog,
                    onContinue = { stage = HiddenAppOpenStage.REASON },
                )
                HiddenAppOpenStage.REASON -> HiddenAppReasonDialog(
                    app = app,
                    reason = reason,
                    onReasonChange = { reason = it },
                    onBack = { stage = HiddenAppOpenStage.NAME },
                    onContinue = { stage = HiddenAppOpenStage.COUNTDOWN },
                )
                HiddenAppOpenStage.COUNTDOWN -> HiddenAppCountdownDialog(
                    app = app,
                    onCancel = { stage = HiddenAppOpenStage.REASON },
                    onFinished = {
                        val opened = onOpenApp(app, typedName, reason)
                        openFailed = !opened
                        closeDialog()
                    },
                )
            }
        }
    }
}

@Composable
private fun HiddenAppsList(
    apps: List<AppModel>?,
    appLabelGravity: Int,
    openFailed: Boolean,
    onAppClick: (AppModel) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 35.dp, bottom = 28.dp),
    ) {
        FtwText(
            text = "Hidden apps",
            style = FtwTheme.typography.textLarge,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        FtwText(
            text = "Tap one to open it once. It will stay hidden.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        if (openFailed) {
            Spacer(Modifier.height(8.dp))
            FtwText(
                text = "It did not open. It is still hidden.",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        Spacer(Modifier.height(40.dp))

        when {
            apps == null -> FtwText(
                text = "Loading...",
                style = FtwTheme.typography.textLarge,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            apps.isEmpty() -> FtwText(
                text = "No hidden apps",
                style = FtwTheme.typography.textLarge,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(
                    items = apps,
                    key = { "${it.appPackage}|${it.user}|${it.activityClassName.orEmpty()}" },
                ) { app ->
                    AppRow(
                        app = SearchResult.App(
                            appLabel = app.appLabel,
                            appPackage = app.appPackage,
                            activityClassName = app.activityClassName,
                            icon = null,
                            user = app.user,
                        ),
                        appLabelGravity = appLabelGravity,
                        isOtherProfile = app.user != Process.myUserHandle(),
                        onClick = { onAppClick(app) },
                        onLongClick = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun HiddenAppNameDialog(
    app: AppModel,
    typedName: String,
    onTypedNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onContinue: () -> Unit,
) {
    val matches = HiddenAppOpenGate.nameMatches(typedName, app.appLabel)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    HiddenAppModal(
        title = "Type it exactly",
        supportingText = "Type ${app.appLabel} exactly as shown.",
        onDismissRequest = onDismiss,
    ) {
        SimpleTextField(
            value = typedName,
            onValueChange = onTypedNameChange,
            placeholder = "App name",
            capitalization = KeyboardCapitalization.None,
            imeAction = ImeAction.Done,
            onImeAction = { if (matches) onContinue() },
            focusRequester = focusRequester,
        )
        Spacer(Modifier.height(10.dp))
        FtwText(
            text = "Uppercase, lowercase, and every space must match.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(16.dp))
        HiddenAppDialogActions(
            secondaryText = "Cancel",
            onSecondary = onDismiss,
            primaryText = "Next",
            primaryEnabled = matches,
            onPrimary = onContinue,
        )
    }
}

@Composable
private fun HiddenAppReasonDialog(
    app: AppModel,
    reason: String,
    onReasonChange: (String) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    val wordCount = HiddenAppOpenGate.reasonWordCount(reason)
    val valid = HiddenAppOpenGate.reasonIsLongEnough(reason)
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    HiddenAppModal(
        title = "Why, exactly?",
        supportingText = "Why do you want to open ${app.appLabel}?",
        onDismissRequest = onBack,
    ) {
        SimpleTextField(
            value = reason,
            onValueChange = onReasonChange,
            placeholder = "Explain yourself",
            capitalization = KeyboardCapitalization.Sentences,
            singleLine = false,
            focusRequester = focusRequester,
        )
        Spacer(Modifier.height(10.dp))
        FtwText(
            text = "$wordCount / ${HiddenAppOpenGate.MIN_REASON_WORDS} words. At least ${HiddenAppOpenGate.MIN_REASON_CHARACTERS} characters.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(8.dp))
        FtwText(
            text = "Yes, this is deliberately inconvenient.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(16.dp))
        HiddenAppDialogActions(
            secondaryText = "Back",
            onSecondary = onBack,
            primaryText = "I still want it",
            primaryEnabled = valid,
            onPrimary = {
                keyboardController?.hide()
                onContinue()
            },
        )
    }
}

@Composable
private fun HiddenAppModal(
    title: String,
    supportingText: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(FtwTheme.colors.dialogShade)
                .imePadding()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .clip(RoundedCornerShape(16.dp))
                    .background(FtwTheme.colors.primaryInverse)
                    .padding(24.dp),
            ) {
                FtwText(
                    text = title,
                    style = FtwTheme.typography.textLarge,
                    color = FtwTheme.colors.primary,
                )
                Spacer(Modifier.height(4.dp))
                FtwText(
                    text = supportingText,
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primary,
                    alpha = 0.6f,
                )
                Spacer(Modifier.height(16.dp))
                content()
            }
        }
    }
}

@Composable
private fun HiddenAppCountdownDialog(
    app: AppModel,
    onCancel: () -> Unit,
    onFinished: () -> Unit,
) {
    var secondsRemaining by remember { mutableIntStateOf(5) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            secondsRemaining = 5
            repeat(5) {
                delay(1_000)
                secondsRemaining--
            }
            onFinished()
        }
    }

    val progress = (5 - secondsRemaining) / 5f
    HiddenAppModal(
        title = app.appLabel,
        supportingText = "It will stay hidden.",
        onDismissRequest = onCancel,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(FtwTheme.colors.primary.copy(alpha = 0.2f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(2.dp)
                    .background(FtwTheme.colors.primary),
            )
        }
        Spacer(Modifier.height(12.dp))
        FtwText(
            text = "Opening in ${secondsRemaining.coerceAtLeast(1)}",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            HiddenAppDialogAction(text = "Cancel", onClick = onCancel, alpha = 0.6f)
        }
    }
}

@Composable
private fun HiddenAppDialogActions(
    secondaryText: String,
    onSecondary: () -> Unit,
    primaryText: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        HiddenAppDialogAction(text = secondaryText, onClick = onSecondary, alpha = 0.6f)
        Spacer(Modifier.width(12.dp))
        HiddenAppDialogAction(
            text = primaryText,
            enabled = primaryEnabled,
            onClick = onPrimary,
        )
    }
}

@Composable
private fun HiddenAppDialogAction(
    text: String,
    enabled: Boolean = true,
    alpha: Float = 1f,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(8.dp),
    ) {
        FtwText(
            text = text,
            style = FtwTheme.typography.textSmallBold,
            color = FtwTheme.colors.primary,
            modifier = Modifier.alpha(if (enabled) alpha else 0.3f),
        )
    }
}
