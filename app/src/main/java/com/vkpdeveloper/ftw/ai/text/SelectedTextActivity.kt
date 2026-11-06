package com.vkpdeveloper.ftw.ai.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.ai.SendField
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.PillButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheetInPlace
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Ask FTW" and "Rewrite with FTW" in every app's text selection menu
 * (PROCESS_TEXT). Two aliases of this one activity name the two menu entries;
 * the alias decides which sheet opens. A rewrite in an editable field can be
 * put back with Replace; the person still sends it themselves.
 */
class SelectedTextActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            finish()
            return
        }
        val readOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        val rewrite = intent.component?.className?.endsWith(REWRITE_ALIAS) == true

        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val ai = QuickAi(this, AiSurface.SELECTED_TEXT)

        setContent {
            FtwTheme(darkTheme = true) {
                val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                LaunchedEffect(shown.isIdle, shown.currentState) {
                    if (shown.isIdle && !shown.currentState) finish()
                }
                BackHandler { shown.targetState = false }
                AnimatedVisibility(visibleState = shown, enter = EnterTransition.None, exit = ExitTransition.None) {
                    SelectedTextSheet(
                        text = text,
                        rewrite = rewrite,
                        canReplace = rewrite && !readOnly,
                        ai = ai,
                        onReplace = { result ->
                            setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, result))
                            shown.targetState = false
                        },
                        onChat = { prompt ->
                            startActivity(MainActivity.chatIntent(this@SelectedTextActivity, prompt))
                            shown.targetState = false
                        },
                        onDismiss = { shown.targetState = false },
                    )
                }
                ToastHost()
            }
        }
    }

    companion object {
        private const val ASK_ALIAS = "AskFtwText"
        private const val REWRITE_ALIAS = "RewriteWithFtw"

        /** The menu entries only exist while chat is on, so FTW with AI off adds nothing to other apps. */
        fun sync(context: Context, enabled: Boolean = Prefs(context).chatGptEnabled) {
            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            listOf(ASK_ALIAS, REWRITE_ALIAS).forEach { alias ->
                val component = ComponentName(context.packageName, "com.vkpdeveloper.ftw.ai.text.$alias")
                runCatching {
                    if (context.packageManager.getComponentEnabledSetting(component) != state) {
                        context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                    }
                }
            }
        }
    }
}

private enum class Phase { CHOOSE, TYPE, ANSWER }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimatedVisibilityScope.SelectedTextSheet(
    text: String,
    rewrite: Boolean,
    canReplace: Boolean,
    ai: QuickAi,
    onReplace: (String) -> Unit,
    onChat: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf(Phase.CHOOSE) }
    var typing by remember { mutableStateOf<(String) -> TextRequest>({ TextRequest.Ask(it) }) }
    var typingHint by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<TextRequest?>(null) }
    var answer by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current

    fun run(next: TextRequest) {
        request = next
        phase = Phase.ANSWER
        answer = ""
        failure = null
        working = true
        job?.cancel()
        job = scope.launch {
            try {
                if (!ai.available()) {
                    failure = "Connect your AI account in FTW to use this."
                    return@launch
                }
                ai.ask(
                    instructions = SelectedTextPrompts.instructions(next),
                    input = listOf(CodexInputItem.Message("user", SelectedTextPrompts.input(text, next))),
                    cacheKey = "ftw-quick-text",
                ).collect { event -> if (event is QuickEvent.Text) answer += event.delta }
                if (SelectedTextPrompts.isRewrite(next)) answer = SelectedTextPrompts.cleanRewrite(answer)
                if (answer.isBlank()) failure = "No answer came back. Try again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = "Couldn't reach AI. Check your connection and try again."
            } finally {
                working = false
            }
        }
    }

    fun type(hint: String, build: (String) -> TextRequest) {
        typingHint = hint
        typing = build
        typed = ""
        phase = Phase.TYPE
    }

    FtwSheetInPlace(title = if (rewrite) "Rewrite" else "Ask FTW", onDismiss = onDismiss) {
        FtwText(
            text = text,
            style = rowStyle(),
            color = dimColor(),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
        )
        when (phase) {
            Phase.CHOOSE -> if (rewrite) {
                SheetAction("Fix spelling", { run(TextRequest.FixSpelling) })
                SheetAction("Shorter", { run(TextRequest.Shorter) })
                SheetAction("Kinder", { run(TextRequest.Kinder) })
                SheetAction("More formal", { run(TextRequest.MoreFormal) })
                SheetAction("Translate to...", { type("Language, like Hindi") { TextRequest.TranslateTo(it) } })
                SheetAction("Custom...", { type("How should it read?") { TextRequest.Custom(it) } })
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FtwChip("Explain") { run(TextRequest.Explain) }
                    FtwChip("Translate") { run(TextRequest.Translate) }
                    FtwChip("Ask...") { type("Ask about this") { TextRequest.Ask(it) } }
                }
            }
            Phase.TYPE -> SendField(
                value = typed,
                hint = typingHint,
                onValueChange = { typed = it.take(500) },
                onSend = { if (typed.isNotBlank()) run(typing(typed)) },
            )
            Phase.ANSWER -> {
                val error = failure
                when {
                    error != null -> {
                        SheetText(error)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton("Try again") { request?.let(::run) }
                        }
                    }
                    answer.isBlank() -> SheetText("Working...")
                    else -> {
                        FtwText(
                            text = answer,
                            style = FtwTheme.typography.textSmall,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                        if (!working) FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            PillButton("Copy") {
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("FTW", answer))
                            }
                            if (canReplace) PillButton("Replace") { onReplace(answer) }
                            else PillButton("Continue in chat") {
                                onChat(SelectedTextPrompts.chatPrompt(text, requireNotNull(request), answer))
                            }
                        }
                    }
                }
            }
        }
    }
}
