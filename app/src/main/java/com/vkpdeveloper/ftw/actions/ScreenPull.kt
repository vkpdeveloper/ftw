package com.vkpdeveloper.ftw.actions

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.vkpdeveloper.ftw.assistant.ScreenContext
import com.vkpdeveloper.ftw.assistant.VoiceMatcher
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalFiniteDouble
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredBoolean
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.MoneyLogOverlayService
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TaskWhen
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Pull things out of the screen (N19): "add this as a task", "log this spend",
 * "put this on my calendar". The model reads the fields from the screen text
 * the assistant already has; FTW's own stores save them. A field the screen
 * doesn't show, or a pull the model wasn't sure of, is shown before saving.
 * Spends always land on the spend card and events in the calendar app, so
 * the user sees both before they are kept.
 */
internal class ScreenPullTool(context: Context, private val actions: ActionTools) {
    private val app = context.applicationContext

    suspend fun save(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "kind", "title", "amount", "date", "time", "place", "sure")
        val screen = ScreenContext.latest.value?.text
            ?: throw ToolInputException("no_screen", "I can't see a screen to read. Open me on top of the app you want to save from.")
        val title = args.requiredString("title", TaskItem.MAX_TEXT_LENGTH)
        val date = args.optionalString("date", 10)?.also {
            if (!TaskDay.isValid(it)) throw ToolInputException("invalid_date", "Use YYYY-MM-DD for the date.")
        }
        val time = args.optionalString("time", 5)?.also {
            if (!TIME.matches(it)) throw ToolInputException("invalid_argument", "Use HH:MM for the time.")
        }
        val sure = args.requiredBoolean("sure")
        return when (args.requiredString("kind", 10)) {
            "task" -> {
                val save = suspend { addTask(title, date ?: TaskDay.today(), time) }
                if (sure && ScreenPull.onScreen(title, screen)) save()
                else confirm("Do you want me to add the task \"$title\"${whenLabel(date, time)}?", "Add task", save)
            }
            "spend" -> {
                val amount = args.optionalFiniteDouble("amount")?.takeIf { it > 0 && it < 100_000_000 }
                    ?: throw ToolInputException("invalid_argument", "Read the amount from the screen.")
                val open = suspend { spendCard(amount, title) }
                if (sure && ScreenPull.amountOnScreen(amount, screen)) open()
                else confirm("Do you want me to log ${money(amount)} for $title?", "Log spend", open)
            }
            "event" -> {
                val day = date ?: throw ToolInputException("invalid_date", "Read the event's date from the screen.")
                event(title, day, time, args.optionalString("place", 160))
            }
            else -> throw ToolInputException("invalid_argument", "Choose task, spend or event.")
        }
    }

    private fun confirm(prompt: String, label: String, run: suspend () -> ActionResult) =
        ActionResult.Choose(prompt, listOf(ActionResult.Choose.Option(label) { run() }))

    /** Saved at once, with the same Undo toast home shows for tasks. */
    private suspend fun addTask(title: String, date: String, time: String?): ActionResult {
        val repo = TasksRepository(app)
        val added = repo.add(title, date, time)
            ?: throw ToolInputException("tasks_full", "That day is full. It already has ${TasksRepository.MAX_TASKS_PER_DAY} tasks.")
        TasksRepository.notifyChanged()
        FtwToast.show(app, ToastMessage("Task added: ", added.text, action = "Undo", onAction = {
            undoScope.launch {
                if (repo.delete(added.id, date)) TasksRepository.notifyChanged()
            }
        }))
        return ActionResult.Done(JSONObject().put("message", "I've added \"${added.text}\" to your tasks${whenLabel(date, time)}."))
    }

    /** The usual spend card, prefilled: the user picks a category, and its toast has Undo. */
    fun spendCard(amount: Double, merchant: String): ActionResult {
        val repo = MoneyLogRepository(app)
        if (repo.ensureFinanceDirectory().isFailure)
            throw ToolInputException(SPEND_NOT_SET_UP, "I need a folder to keep your spending in.")
        if (!Settings.canDrawOverlays(app))
            throw ToolInputException(OVERLAY_PERMISSION, "I need to show over other apps to open the spend card.")
        // Written out: 10000000.0 would turn into 1.0E7.
        val plain = String.format(Locale.US, "%.2f", amount)
        val pending = SmsTransactionParser.parseManualSpend("spent $plain ${merchant.take(80)}".trim(), System.currentTimeMillis())
            ?: throw ToolInputException("invalid_argument", "Give the amount as a number above zero.")
        repo.addPending(pending)
        app.startService(Intent(app, MoneyLogOverlayService::class.java))
        return ActionResult.Done(JSONObject().put("message", "I've filled in ${money(amount)}${if (merchant.isBlank()) "" else " for $merchant"}. Pick a category to save it."))
    }

    private suspend fun event(title: String, date: String, clock: String?, place: String?): ActionResult {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)
            ?: throw ToolInputException("invalid_date", "Use YYYY-MM-DD for the date.")
        val start = Calendar.getInstance().apply {
            time = day
            if (clock != null) {
                set(Calendar.HOUR_OF_DAY, clock.substringBefore(':').toInt())
                set(Calendar.MINUTE, clock.substringAfter(':').toInt())
            }
        }.timeInMillis
        val end = start + if (clock == null) DAY_MS else HOUR_MS
        val intent = AppIntents.calendarEvent(title, start, end, allDay = clock == null, place)
        return actions.openIn(listOf(intent), null, "There's no calendar app on this phone.") {
            "\"$title\" is ready in ${it.label}${whenLabel(date, clock)}. Save it there."
        }
    }

    private fun whenLabel(date: String?, time: String?): String {
        val day = date?.takeIf { it != TaskDay.today() }?.let { TaskWhen.day(it, TaskDay.today()) }
        return listOfNotNull(day, time).joinToString(" ").let { if (it.isEmpty()) "" else ", $it" }
    }

    private fun money(amount: Double) =
        CurrencyController.format(Prefs(app), amount, if (amount % 1.0 == 0.0) 0 else 2)

    companion object {
        const val OVERLAY_PERMISSION = "overlay_permission"
        const val SPEND_NOT_SET_UP = "spend_not_set_up"
        private val TIME = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
        private const val HOUR_MS = 60 * 60_000L
        private const val DAY_MS = 24 * HOUR_MS

        /** Outlives the assistant, which may be gone by the time Undo is tapped. */
        private val undoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** Whether what the model pulled is really on the screen, so it can be saved without asking. */
internal object ScreenPull {
    /** At least two thirds of the value's words appear on screen. */
    fun onScreen(value: String, screen: String): Boolean {
        val words = VoiceMatcher.normalize(value).split(' ').filter { it.length >= 3 }
        if (words.isEmpty()) return false
        val shown = VoiceMatcher.normalize(screen).split(' ').toSet()
        return words.count { it in shown } * 3 >= words.size * 2
    }

    /** The screen shows this exact amount, written as "1,250", "1250.00" or "₹1,250". */
    fun amountOnScreen(amount: Double, screen: String): Boolean =
        AMOUNT.findAll(screen).any { match ->
            match.value.replace(",", "").toDoubleOrNull()?.let { kotlin.math.abs(it - amount) < 0.005 } == true
        }

    private val AMOUNT = Regex("\\d[\\d,]*(?:\\.\\d{1,2})?")
}
