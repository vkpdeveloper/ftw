package com.vkpdeveloper.ftw.ai.capture

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.finance.MoneyLogOverlayService
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.logs.QuickLogParser
import com.vkpdeveloper.ftw.logs.QuickLogRepository
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskLineParser
import com.vkpdeveloper.ftw.tasks.TaskWhen
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What a capture turned into: [where] is the toast's lead ("Task added"). */
data class Saved(val where: String, val what: String)

/**
 * Writes a routed capture and says where it went in one toast. A spend opens
 * the usual spend pop-up instead, which has its own Undo.
 */
class CaptureSaver(context: Context) {
    private val app = context.applicationContext

    suspend fun save(capture: Capture): Saved = when (capture) {
        is Capture.Spend -> spend(capture.query)
        is Capture.Log -> log(capture)
        is Capture.Task -> task(capture.text)
        is Capture.Note -> note(capture.text)
        // Without the model there's no key to file a fact under; it's kept as a note.
        is Capture.Remember -> note(capture.text)
        // Most unclaimed sentences are things to do; the toast says so, with Undo.
        is Capture.Unsure -> task(capture.text)
    }

    suspend fun save(pick: CapturePick, original: String): Saved = when (pick.kind) {
        "task" -> task(pick.text)
        "remember" -> remember(pick)
        "log" -> QuickLogParser.parse(pick.text)?.let { log(Capture.Log(it)) } ?: note(original)
        else -> note(pick.text)
    }

    private fun spend(query: String): Saved {
        val transaction = SmsTransactionParser.parseManualSpend(query, System.currentTimeMillis())
            ?: error("Not a spend")
        MoneyLogRepository(app).addPending(transaction)
        // Over another app the overlay asks now; on home, MainActivity asks on resume.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(app)) {
            app.startService(Intent(app, MoneyLogOverlayService::class.java))
        }
        return Saved("Spend", query)
    }

    private suspend fun log(capture: Capture.Log): Saved {
        withContext(Dispatchers.IO) { QuickLogRepository(app).append(capture.entry).getOrThrow() }
        return Saved("Logged", capture.entry.preview).also(::say)
    }

    private suspend fun task(text: String): Saved {
        val dayFirst = DateFormat.getDateFormatOrder(app).let { it.indexOf('d') < it.indexOf('M') }
        val line = TaskLineParser.parse(text, dayFirst = dayFirst)
        val today = TaskDay.today()
        val date = line.date ?: today
        val added = TasksRepository(app).add(line.text, date, line.time)
            ?: error("${TaskWhen.day(date, today)} already has ${TasksRepository.MAX_TASKS_PER_DAY} tasks")
        TasksRepository.notifyChanged()
        val where = if (date == today) "Task added" else "Task added for ${TaskWhen.day(date, today).lowercase()}"
        return Saved(where, added.text).also(::say)
    }

    private suspend fun remember(pick: CapturePick): Saved {
        MemoryRepository(app).remember(pick.key, pick.question, pick.answer)
        return Saved("Remembered", pick.answer).also(::say)
    }

    private suspend fun note(text: String): Saved = withContext(Dispatchers.IO) {
        val dir = FtwRoot.subDirectory(app, NOTES_DIR) ?: error("Set the storage folder first")
        val name = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date()) + ".md"
        val file = FtwRoot.createFile(app, dir, "text/markdown", name) ?: error("Could not save the note")
        app.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write("$text\n".toByteArray()) }
            ?: error("Could not save the note")
        Saved("Saved as note", text).also(::say)
    }

    private fun say(saved: Saved) {
        FtwToast.show(app, ToastMessage("${saved.where}: ${saved.what}"))
    }

    companion object {
        const val NOTES_DIR = "notes"
    }
}
