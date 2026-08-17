package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Process
import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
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

    BackHandler(enabled = stage != HiddenAppOpenStage.APPS) {
        stage = when (stage) {
            HiddenAppOpenStage.APPS -> HiddenAppOpenStage.APPS
            HiddenAppOpenStage.NAME -> HiddenAppOpenStage.APPS
            HiddenAppOpenStage.REASON -> HiddenAppOpenStage.NAME
            HiddenAppOpenStage.COUNTDOWN -> HiddenAppOpenStage.REASON
        }
    }

    when (stage) {
        HiddenAppOpenStage.APPS -> HiddenAppsList(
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

        HiddenAppOpenStage.NAME -> selectedApp?.let { app ->
            HiddenAppNameCheck(
                app = app,
                typedName = typedName,
                onTypedNameChange = { typedName = it },
                onContinue = { stage = HiddenAppOpenStage.REASON },
            )
        }

        HiddenAppOpenStage.REASON -> selectedApp?.let { app ->
            HiddenAppReasonCheck(
                app = app,
                reason = reason,
                onReasonChange = { reason = it },
                onContinue = { stage = HiddenAppOpenStage.COUNTDOWN },
            )
        }

        HiddenAppOpenStage.COUNTDOWN -> selectedApp?.let { app ->
            HiddenAppCountdown(
                app = app,
                appLabelGravity = appLabelGravity,
                onFinished = {
                    val opened = onOpenApp(app, typedName, reason)
                    openFailed = !opened
                    selectedApp = null
                    typedName = ""
                    reason = ""
                    stage = HiddenAppOpenStage.APPS
                },
            )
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
private fun HiddenAppNameCheck(
    app: AppModel,
    typedName: String,
    onTypedNameChange: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val matches = HiddenAppOpenGate.nameMatches(typedName, app.appLabel)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    RitualQuestion(
        title = "Type it exactly",
        prompt = "Type ${app.appLabel} exactly as shown.",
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
        Spacer(Modifier.height(28.dp))
        RitualAction(text = "NEXT", enabled = matches, onClick = onContinue)
    }
}

@Composable
private fun HiddenAppReasonCheck(
    app: AppModel,
    reason: String,
    onReasonChange: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val wordCount = HiddenAppOpenGate.reasonWordCount(reason)
    val valid = HiddenAppOpenGate.reasonIsLongEnough(reason)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    RitualQuestion(
        title = "Why, exactly?",
        prompt = "Why do you want to open ${app.appLabel}?",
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
        Spacer(Modifier.height(28.dp))
        RitualAction(text = "I STILL WANT IT", enabled = valid, onClick = onContinue)
    }
}

@Composable
private fun RitualQuestion(
    title: String,
    prompt: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp),
    ) {
        FtwText(text = title, style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(40.dp))
        FtwText(text = prompt, style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(18.dp))
        content()
    }
}

@Composable
private fun HiddenAppCountdown(
    app: AppModel,
    appLabelGravity: Int,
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
    val alignment = gravityToAlignment(appLabelGravity)
    val textAlign = gravityToTextAlign(appLabelGravity)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = 88.dp, bottom = 28.dp),
    ) {
        FtwText(
            text = app.appLabel,
            style = FtwTheme.typography.textLarge,
            textAlign = textAlign,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(2.dp)
                .align(alignment)
                .background(FtwTheme.colors.primaryShadeDark),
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
            textAlign = textAlign,
            color = FtwTheme.colors.primaryTrans50,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun RitualAction(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmallBold,
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.35f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
    )
}

private fun gravityToTextAlign(gravity: Int): TextAlign = when (gravity) {
    Gravity.END, Gravity.RIGHT -> TextAlign.End
    Gravity.CENTER, Gravity.CENTER_HORIZONTAL -> TextAlign.Center
    else -> TextAlign.Start
}

private fun gravityToAlignment(gravity: Int): Alignment.Horizontal = when (gravity) {
    Gravity.END, Gravity.RIGHT -> Alignment.End
    Gravity.CENTER, Gravity.CENTER_HORIZONTAL -> Alignment.CenterHorizontally
    else -> Alignment.Start
}
