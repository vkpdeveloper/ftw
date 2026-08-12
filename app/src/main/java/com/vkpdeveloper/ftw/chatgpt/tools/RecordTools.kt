package com.vkpdeveloper.ftw.chatgpt.tools

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MonthlySpendReportGenerator
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsRepository
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.logs.QuickLogParser
import org.json.JSONArray
import org.json.JSONObject

/**
 * The finance and personal-record half of the catalog: the queries and
 * mutations the app already performs on its own data, exposed so a
 * conversation can end in recorded state instead of a suggestion.
 */
internal class RecordTools(private val context: Context) {

    // ── Finance ───────────────────────────────────────────────────────────

    suspend fun getSpendBreakdown(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "start_date", "end_date", "group_by", "limit")
        val range = ToolInput.dateRange(args.requiredString("start_date"), args.requiredString("end_date"))
        val groupBy = args.requiredString("group_by", maxLength = 20)
        if (groupBy !in GROUP_BY_VALUES) {
            throw ToolInputException("invalid_argument", "group_by must be merchant or category.")
        }
        val limit = args.requiredInt("limit", 1, MAX_BREAKDOWN_ROWS)
        requireFinanceRoot()
        SpentsRepository(context).syncAll()

        val dao = SpentsDatabase.getInstance(context).spentsDao()
        val rows = if (groupBy == "merchant") {
            dao.monthlySpendByMerchant(range.start, range.end).map { it.merchant to it.total }
        } else {
            dao.monthlySpendByCategory(range.start, range.end).map { it.category to it.total }
        }
        val total = rows.sumOf { it.second }

        return JSONObject()
            .put("start_date", range.start)
            .put("end_date", range.end)
            .put("group_by", groupBy)
            .put("spend_total", total)
            .put("groups", JSONArray().apply {
                rows.take(limit).forEach { (label, amount) ->
                    put(JSONObject()
                        .put("label", label.ifBlank { "Uncategorized" }.safeText(120))
                        .put("total", amount)
                        .put("share_percent", if (total > 0.0) (amount / total) * 100.0 else 0.0))
                }
            })
            .put("group_count", rows.size)
            .put("truncated", rows.size > limit)
    }

    suspend fun getMonthlyReport(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "month")
        val month = args.optionalString("month", maxLength = 7)
        requireFinanceRoot()
        val generator = MonthlySpendReportGenerator(context)
        val result = if (month == null) {
            generator.generatePreviousMonth()
        } else {
            if (!MONTH_PATTERN.matches(month)) {
                throw ToolInputException("invalid_argument", "month must be formatted YYYY-MM.")
            }
            generator.generate(reportMonth(month))
        } ?: throw ToolInputException(
            "report_unavailable",
            "The report could not be generated. FTW needs a writable Root folder.",
        )

        val markdown = readMarkdown(result)
            ?: throw ToolInputException("report_unavailable", "The report file could not be read back.")
        return JSONObject()
            .put("month", result.month.id)
            .put("title", result.month.title)
            .put("start_date", result.month.startDay)
            .put("end_date", result.month.endDay)
            .put("file_name", result.fileName.safeText(120))
            .put("report_markdown", markdown.take(MAX_REPORT_CHARS))
            .put("truncated", markdown.length > MAX_REPORT_CHARS)
            .put("note", "These are the same figures FTW writes to the user's monthly report file.")
    }

    fun manageSubscription(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "action", "subscription_id", "name", "amount", "debit_day")
        val action = args.requiredString("action", maxLength = 20)
        requireFinanceRoot()

        return when (action) {
            "add" -> {
                val name = args.optionalString("name", maxLength = 120)
                    ?: throw ToolInputException("invalid_argument", "add requires name.")
                val amount = args.optionalFiniteDouble("amount")
                    ?: throw ToolInputException("invalid_argument", "add requires amount.")
                if (amount <= 0.0 || amount > MAX_SUBSCRIPTION_AMOUNT) {
                    throw ToolInputException("invalid_argument", "amount must be positive and under $MAX_SUBSCRIPTION_AMOUNT.")
                }
                val debitDay = args.optionalInt("debit_day", 1, 31)
                    ?: throw ToolInputException("invalid_argument", "add requires debit_day between 1 and 31.")
                SubscriptionStore.addSubscription(context, name, amount, debitDay)
                JSONObject()
                    .put("written", true)
                    .put("action", action)
                    .put("name", name.safeText(120))
                    .put("amount", amount)
                    .put("debit_day", debitDay)
                    .put("note", "An existing subscription with the same name is updated and undeleted rather than duplicated.")
            }
            "delete", "record_debit" -> {
                val id = args.optionalString("subscription_id", maxLength = 40)
                    ?.toLongOrNull()
                    ?: throw ToolInputException("invalid_argument", "$action requires the subscription_id from list_subscriptions.")
                val existing = SubscriptionStore.read(context).firstOrNull { it.id == id }
                    ?: throw ToolInputException("subscription_not_found", "No subscription with that id exists.")
                if (action == "delete") {
                    SubscriptionStore.deleteSubscription(context, id)
                } else {
                    if (existing.deleted) {
                        throw ToolInputException("subscription_deleted", "That subscription is deleted, so a debit cannot be recorded against it.")
                    }
                    SubscriptionStore.recordDebit(context, id)
                }
                JSONObject()
                    .put("written", true)
                    .put("action", action)
                    .put("subscription_id", id.toString())
                    .put("name", existing.name.safeText(120))
                    .put("amount", existing.amount)
            }
            else -> throw ToolInputException("invalid_action", "Unsupported subscription action.")
        }
    }

    // ── Habits ────────────────────────────────────────────────────────────

    suspend fun markHabit(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "habit_id", "action", "note")
        val habitId = args.requiredString("habit_id", maxLength = 100)
        val action = args.requiredString("action", maxLength = 20)
        val note = args.optionalString("note", maxLength = MAX_HABIT_NOTE_LENGTH)
        HabitsRegistry.reload(context)
        val habit = HabitsRegistry.byId(habitId)
            ?: throw ToolInputException("habit_not_found", "No habit with that id exists.")
        if (!habit.enabled) {
            throw ToolInputException("habit_disabled", "That habit is disabled, so today cannot be marked.")
        }
        val repo = HabitsRepository(context)

        return when (action) {
            "mark" -> {
                val before = repo.evaluate(habitId)
                    ?: throw ToolInputException("habit_not_found", "No habit with that id exists.")
                // markToday silently no-ops on off-days, pre-start days, and
                // repeat taps, so compare state rather than trusting the call.
                val after = repo.markToday(habitId)
                    ?: throw ToolInputException("habit_not_found", "No habit with that id exists.")
                if (!after.isDoneToday) {
                    throw ToolInputException(
                        "habit_not_markable",
                        "Today is not a scheduled day for this habit, or it starts later.",
                    )
                }
                if (note != null) repo.saveHowItWentNote(habitId, note)
                habitResult(habit.name, action, after.doneDays, after.elapsedDays, true)
                    .put("already_done", before.isDoneToday)
                    .putNullable("note", note)
            }
            "unmark" -> {
                if (note != null) {
                    throw ToolInputException("invalid_argument", "unmark does not accept a note.")
                }
                val after = repo.unmarkToday(habitId)
                    ?: throw ToolInputException("habit_not_found", "No habit with that id exists.")
                habitResult(habit.name, action, after.doneDays, after.elapsedDays, after.isDoneToday)
            }
            else -> throw ToolInputException("invalid_action", "Unsupported habit action.")
        }
    }

    // ── Quick logs ────────────────────────────────────────────────────────

    fun parseQuickLog(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "text")
        val text = args.requiredString("text", maxLength = MAX_QUICK_LOG_TEXT_LENGTH)
        val entry = QuickLogParser.parse(text)
            ?: throw ToolInputException(
                "unparsed_log",
                "That text is not FTW quick-log grammar. Supported forms: weight 72.4, mood 4 tired, " +
                    "water 250, read 30 atomic habits, did 12 bench press, journal <text>.",
            )
        return JSONObject()
            .put("kind", entry.kind)
            .putNullable("value", entry.value)
            .putNullable("note", entry.note?.safeText(MAX_QUICK_LOG_TEXT_LENGTH))
            .putNullable("exercise", entry.exercise?.safeText(120))
            .put("preview", entry.preview.safeText(MAX_QUICK_LOG_TEXT_LENGTH))
            .put("note_for_model", "Nothing was written. Pass these fields to append_log to record the entry.")
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private fun habitResult(
        name: String,
        action: String,
        doneDays: Int,
        elapsedDays: Int,
        doneToday: Boolean,
    ): JSONObject = JSONObject()
        .put("written", true)
        .put("action", action)
        .put("habit_name", name.safeText(24))
        .put("done_today", doneToday)
        .put("days_done", doneDays)
        .put("days_elapsed", elapsedDays)

    private fun reportMonth(month: String): MonthlySpendReportGenerator.ReportMonth {
        val calendar = java.util.Calendar.getInstance().apply {
            val year = month.substring(0, 4).toInt()
            val monthIndex = month.substring(5, 7).toInt() - 1
            if (monthIndex !in 0..11) {
                throw ToolInputException("invalid_argument", "month must be formatted YYYY-MM.")
            }
            clear()
            set(year, monthIndex, 1)
        }
        val start = calendar.clone() as java.util.Calendar
        val end = (calendar.clone() as java.util.Calendar).apply {
            set(java.util.Calendar.DAY_OF_MONTH, getActualMaximum(java.util.Calendar.DAY_OF_MONTH))
        }
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        return MonthlySpendReportGenerator.ReportMonth(
            id = month,
            idName = java.text.SimpleDateFormat("MMMM-yyyy", java.util.Locale.US)
                .format(start.time)
                .lowercase(java.util.Locale.US),
            title = java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault()).format(start.time),
            startDay = iso.format(start.time),
            endDay = iso.format(end.time),
        )
    }

    private fun readMarkdown(result: MonthlySpendReportGenerator.ReportResult): String? = runCatching {
        context.contentResolver.openInputStream(result.uri)?.bufferedReader()?.use { it.readText() }
    }.getOrNull()

    private fun requireFinanceRoot() {
        if (Prefs(context).moneyLogDirectoryUri.isBlank()) {
            throw ToolInputException("root_not_configured", "Set the FTW Root before reading finance data.")
        }
    }

    companion object {
        val GROUP_BY_VALUES = listOf("category", "merchant")
        val SUBSCRIPTION_ACTIONS = listOf("add", "delete", "record_debit")
        val HABIT_ACTIONS = listOf("mark", "unmark")

        const val MAX_QUICK_LOG_TEXT_LENGTH = 500
        const val MAX_HABIT_NOTE_LENGTH = 1_000

        private const val MAX_BREAKDOWN_ROWS = 25
        private const val MAX_REPORT_CHARS = 12_000
        private const val MAX_SUBSCRIPTION_AMOUNT = 10_000_000.0
        private val MONTH_PATTERN = Regex("^\\d{4}-\\d{2}$")
    }
}
