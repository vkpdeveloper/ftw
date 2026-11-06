package com.vkpdeveloper.ftw.briefs

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.logs.QuickLogEntry
import com.vkpdeveloper.ftw.logs.QuickLogRepository
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SheetField
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The morning brief's lines for this home open only: loaded on the first
 * start after the morning time, gone once home stops.
 */
@Composable
fun rememberMorningBrief(): Pair<List<String>, () -> Unit> {
    val context = LocalContext.current
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var started by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { started++ }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { lines = emptyList() }
    LaunchedEffect(started) {
        if (started == 0 || !MorningBrief.due(context)) return@LaunchedEffect
        // Marked first, so a slow model never shows it twice.
        BriefState.markShown(context, MorningBrief.KIND, SpentsCalendar.today())
        lines = withContext(Dispatchers.IO) { MorningBrief.lines(context) }
    }
    return lines to { lines = emptyList() }
}

/** Up to five quiet lines under the date, then Read aloud and Done. */
@Composable
fun MorningBriefLines(lines: List<String>, horizontalAlignment: Alignment.Horizontal, onDone: () -> Unit, modifier: Modifier = Modifier) {
    if (lines.isEmpty()) return
    val context = LocalContext.current
    val speaker = remember { Speaker(context) }
    DisposableEffect(speaker) { onDispose { speaker.stop() } }
    Column(modifier = modifier.padding(top = 14.dp), horizontalAlignment = horizontalAlignment) {
        lines.forEach { line ->
            FtwText(text = line, style = FtwTheme.typography.textSmall, alpha = 0.8f, modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp))
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            SmallWord("Read aloud") { speaker.say(lines.joinToString(". ")) }
            SmallWord("Done") {
                speaker.stop()
                onDone()
            }
        }
    }
}

@Composable
private fun SmallWord(text: String, onClick: () -> Unit) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall,
        alpha = 0.5f,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 3.dp, vertical = 8.dp),
    )
}

/** Speaks with the phone's own voice; made on first use, shut down with the brief. */
private class Speaker(private val context: Context) {
    private var tts: TextToSpeech? = null

    fun say(text: String) {
        val existing = tts
        if (existing != null) {
            existing.speak(text, TextToSpeech.QUEUE_FLUSH, null, "brief")
            return
        }
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "brief")
        }
        tts = engine
    }

    fun stop() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}

/**
 * The evening wrap-up as a sheet on home: the day's lines, the tasks still
 * open (tap one to mark it done, or move it to tomorrow), and one line about
 * today saved as a journal entry.
 */
@Composable
fun EveningWrapOnHome() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf<List<String>?>(null) }
    val open = remember { mutableStateListOf<TaskItem>() }
    var started by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { started++ }
    LaunchedEffect(started) {
        if (started == 0 || !EveningWrap.due(context)) return@LaunchedEffect
        BriefState.markShown(context, EveningWrap.KIND, SpentsCalendar.today())
        val facts = withContext(Dispatchers.IO) { DayFactsLoader.load(context) }
        val tasks = withContext(Dispatchers.IO) {
            runCatching { TasksRepository(context).todayTasks() }.getOrDefault(emptyList()).filter { it.isActive && !it.done }
        }
        open.clear()
        open.addAll(tasks)
        lines = BriefLines.evening(facts)
    }
    val shown = lines ?: return
    var note by remember { mutableStateOf("") }
    FtwSheet(onDismiss = { lines = null }, title = "Today") {
        shown.forEach { SheetText(it) }
        if (open.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            open.toList().forEach { task ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    FtwText(
                        text = task.text,
                        style = FtwTheme.typography.textSmall,
                        maxLines = 1,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                scope.launch {
                                    runCatching { TasksRepository(context).setDone(task.id, true) }
                                    TasksRepository.notifyChanged()
                                    open.remove(task)
                                }
                            }
                            .padding(vertical = 10.dp),
                    )
                    SmallWord("Tomorrow") {
                        scope.launch {
                            val repo = TasksRepository(context)
                            runCatching {
                                if (repo.add(task.text, com.vkpdeveloper.ftw.tasks.TaskDay.addDays(com.vkpdeveloper.ftw.tasks.TaskDay.today(), 1), task.time) != null) {
                                    repo.delete(task.id)
                                }
                            }
                            TasksRepository.notifyChanged()
                            open.remove(task)
                        }
                    }
                }
            }
        }
        SheetField(value = note, onValueChange = { note = it.take(QuickLogRepository.MAX_NOTE_LENGTH) }, hint = "One line about today")
        SolidButton("Done", modifier = Modifier.fillMaxWidth()) {
            val text = note.trim()
            if (text.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    QuickLogRepository(context).append(QuickLogEntry(kind = "journal", value = null, note = text, preview = text))
                }
            }
            lines = null
        }
    }
}
