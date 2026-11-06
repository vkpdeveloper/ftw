package com.vkpdeveloper.ftw.ai.screen

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The sheet FTW opens as the phone's assistant: "Looking at: App" (tap to
 * leave the screen out), what can be acted on right away (N19), and a
 * question, answered with the screen as context (N18).
 */
class ScreenAskActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = ScreenContext.take()
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val ai = QuickAi(this, AiSurface.SCREEN)

        setContent {
            FtwTheme(darkTheme = true) {
                val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                LaunchedEffect(shown.isIdle, shown.currentState) {
                    if (shown.isIdle && !shown.currentState) finish()
                }
                BackHandler { shown.targetState = false }
                AnimatedVisibility(visibleState = shown, enter = EnterTransition.None, exit = ExitTransition.None) {
                    ScreenAskSheet(
                        screen = screen,
                        ai = ai,
                        onChat = { prompt ->
                            startActivity(MainActivity.chatIntent(this@ScreenAskActivity, prompt))
                            shown.targetState = false
                        },
                        onDone = { shown.targetState = false },
                    )
                }
                ToastHost()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimatedVisibilityScope.ScreenAskSheet(screen: ScreenSnapshot?, ai: QuickAi, onChat: (String) -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var useScreen by remember { mutableStateOf(screen != null) }
    var typed by remember { mutableStateOf("") }
    var question by remember { mutableStateOf<String?>(null) }
    var answer by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val finds by produceState(emptyList<ScreenFind>(), screen) {
        value = screen?.let { withContext(Dispatchers.Default) { ScreenFinds.find(context, it.text) } }.orEmpty()
    }
    val shared = screen.takeIf { useScreen }
    val reading by ReadAloudService.reading.collectAsState()

    fun ask(next: String) {
        question = next
        answer = ""
        failure = null
        working = true
        job?.cancel()
        job = scope.launch {
            try {
                ai.unavailable()?.let {
                    failure = it
                    return@launch
                }
                ai.ask(
                    instructions = ScreenPrompts.instructions(withScreen = shared != null),
                    input = listOf(CodexInputItem.Message("user", ScreenPrompts.input(next, shared))),
                    cacheKey = "ftw-quick-screen",
                    sent = ScreenPrompts.sent(shared),
                ).collect { event -> if (event is QuickEvent.Text) answer += event.delta }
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

    FtwSheetInPlace(title = "Ask FTW", onDismiss = onDone) {
        if (screen != null) {
            FtwText(
                text = if (useScreen) "Looking at: ${screen.appLabel}  ×" else "Not using the screen",
                style = rowStyle(),
                color = dimColor(),
                maxLines = 1,
                modifier = Modifier
                    .clickable { useScreen = !useScreen }
                    .padding(horizontal = 4.dp)
                    .padding(bottom = 4.dp),
            )
        }
        val asked = question
        if (asked == null) {
            if (useScreen) finds.forEach { find ->
                SheetAction(find.label, {
                    if (find.open(context)) onDone()
                })
            }
            if (shared != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FtwChip("Summarise") { ask(ScreenPrompts.SUMMARISE) }
                FtwChip("Explain") { ask(ScreenPrompts.EXPLAIN) }
                // Reading goes on after the sheet closes; Pause and Stop sit in its notification.
                if (reading) FtwChip("Stop reading") { ReadAloudService.stop(context) }
                else FtwChip("Read aloud") {
                    ReadAloudService.start(context, shared.appLabel, shared.text)
                    onDone()
                }
            }
            SendField(
                value = typed,
                hint = if (shared != null) "Ask about this screen" else "Ask anything",
                onValueChange = { typed = it.take(1000) },
                onSend = { if (typed.isNotBlank()) ask(typed) },
            )
        } else {
            val error = failure
            when {
                error != null -> {
                    SheetText(error)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Try again") { ask(asked) }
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
                        PillButton("Continue in chat") { onChat(ScreenPrompts.chatPrompt(asked, shared, answer)) }
                    }
                }
            }
        }
    }
}
