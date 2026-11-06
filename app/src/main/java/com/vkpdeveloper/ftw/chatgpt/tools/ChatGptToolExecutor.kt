package com.vkpdeveloper.ftw.chatgpt.tools

import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiSettingsChanges
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import android.content.Context
import com.vkpdeveloper.ftw.actions.ActionCatalog
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryDocument
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryStoreException
import com.vkpdeveloper.ftw.data.BudgetData
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsRepository
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.logs.QuickLogEntry
import com.vkpdeveloper.ftw.logs.QuickLogRepository
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Executes only the allowlisted, structured tools in [ChatGptToolCatalog]. */
class ChatGptToolExecutor(
    context: Context,
    private val canRunDeviceAction: () -> Boolean = { true },
    /** Who is asking, for receipts. */
    private val surface: com.vkpdeveloper.ftw.ai.AiSurface = com.vkpdeveloper.ftw.ai.AiSurface.CHAT,
) {
    private val appContext = context.applicationContext
    private val memories = MemoryRepository(appContext)
    private val launcher = LauncherTools(appContext)
    private val records = RecordTools(appContext)
    private val actions = ActionCatalog.Executor(appContext, canRunDeviceAction)
    private val calendar = com.vkpdeveloper.ftw.calendar.CalendarTools(appContext)

    suspend fun executeOutput(
        name: String,
        argumentsJson: String,
        userApproved: Boolean = false,
    ): String {
        val arguments = try {
            parseArguments(argumentsJson)
        } catch (e: ToolInputException) {
            return failure(name, e.code, e.message ?: "Invalid tool arguments.").toString()
        }
        return execute(name, arguments, userApproved).toString()
    }

    suspend fun execute(
        name: String,
        arguments: JSONObject,
        userApproved: Boolean = false,
    ): JSONObject = withContext(Dispatchers.IO) {
        val spec = ChatGptToolCatalog.find(name)
            ?: return@withContext failure(name, "unknown_tool", "This tool is not available.")
        if (name == "propose_config_change") {
            AiSettingsChanges.refusal(AppConfigStore.live(appContext), arguments)
                ?.let { return@withContext failure(name, "not_allowed", it) }
        }
        if (spec.requiresApprovalFor(arguments, com.vkpdeveloper.ftw.ai.AiTrust.trustedTools(appContext)) && !userApproved) {
            return@withContext failure(
                name,
                "approval_required",
                "Explicit user approval is required before this action can run.",
                retryable = true,
            )
        }

        try {
            val data = when (name) {
                "get_spend_summary" -> getSpendSummary(arguments)
                "list_transactions" -> listTransactions(arguments)
                "get_budget_overview" -> getBudgetOverview(arguments)
                "list_subscriptions" -> listSubscriptions(arguments)
                "get_spend_breakdown" -> records.getSpendBreakdown(arguments)
                "get_monthly_report" -> records.getMonthlyReport(arguments)
                "manage_subscription" -> records.manageSubscription(arguments)
                "list_log_kinds" -> listLogKinds(arguments)
                "read_logs" -> readLogs(arguments)
                "parse_quick_log" -> records.parseQuickLog(arguments)
                "list_habits" -> listHabits(arguments)
                "get_habit_history" -> getHabitHistory(arguments)
                "mark_habit" -> records.markHabit(arguments)
                "get_screen_time" -> launcher.getScreenTime(arguments)
                "get_app_usage_patterns" -> launcher.getAppUsagePatterns(arguments)
                "list_installed_apps" -> launcher.listInstalledApps(arguments)
                "run_system_command" -> launcher.runSystemCommand(arguments)
                "set_deep_mode" -> withContext(Dispatchers.Main.immediate) {
                    requireDeviceActionAllowed()
                    launcher.setDeepMode(arguments)
                }
                "set_alarm", "start_timer" -> withContext(Dispatchers.Main) {
                    requireDeviceActionAllowed()
                    ClockTools.execute(appContext, name, arguments)
                }
                "open_app" -> AppLaunchTools.execute(appContext, arguments, canRunDeviceAction)
                "get_deep_work_history" -> launcher.getDeepWorkHistory(arguments)
                "get_device_glance" -> launcher.getDeviceGlance(arguments)
                "get_steps" -> launcher.getSteps(arguments)
                "recall_memories" -> recallMemories(requireMemoryOn(arguments))
                "remember_memory" -> rememberMemory(requireMemoryOn(arguments))
                "forget_memory" -> forgetMemory(arguments)
                "suggest_memory" -> suggestMemory(requireMemoryOn(arguments))
                "get_settings" -> JSONObject().put("settings", AiSettingsChanges.readable(AppConfigStore.live(appContext)))
                "propose_config_change" -> changeSettings(arguments)
                "list_tasks" -> listTasks(arguments)
                "add_tasks" -> addTasks(arguments)
                "update_task" -> updateTask(arguments)
                "append_log" -> appendLog(arguments)
                in ActionCatalog.names -> actions.execute(name, arguments)
                in com.vkpdeveloper.ftw.calendar.CalendarTools.NAMES -> calendar.execute(name, arguments)
                in com.vkpdeveloper.ftw.index.IndexTools.NAMES -> com.vkpdeveloper.ftw.index.IndexTools.execute(appContext, name, arguments)
                else -> return@withContext failure(name, "unknown_tool", "This tool is not available.")
            }
            withReceipt(name, arguments, success(name, data))
        } catch (e: ToolInputException) {
            failure(name, e.code, e.message ?: "Invalid tool arguments.")
        } catch (e: MemoryStoreException) {
            failure(name, e.code, e.message ?: "The memory store could not complete.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            failure(name, "tool_failed", "The local tool could not complete.", retryable = true)
        }
    }

    private fun requireDeviceActionAllowed() {
        if (!canRunDeviceAction()) throw ToolInputException("assistant_closed", "Assistant closed. No action was sent.")
    }

    private suspend fun getSpendSummary(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "start_date", "end_date")
        val range = ToolInput.dateRange(args.requiredString("start_date"), args.requiredString("end_date"))
        requireFinanceRoot()
        SpentsRepository(appContext).syncAll()
        val dao = SpentsDatabase.getInstance(appContext).spentsDao()
        val totals = dao.spendSummary(range.start, range.end)
        val categories = dao.monthlySpendByCategory(range.start, range.end).take(MAX_BREAKDOWN_ROWS)
        val merchants = dao.monthlySpendByMerchant(range.start, range.end).take(MAX_BREAKDOWN_ROWS)
        return JSONObject()
            .put("start_date", range.start)
            .put("end_date", range.end)
            .put("spend_total", totals.spendTotal)
            .put("spend_transaction_count", totals.spendCount)
            .put("investment_total", totals.investmentTotal)
            .put("savings_total", totals.savingsTotal)
            .put("self_total", totals.selfTotal)
            .put("credit_total", totals.creditTotal)
            .put("by_category", JSONArray().apply {
                categories.forEach { row ->
                    put(JSONObject().put("category", row.category.safeText(80)).put("total", row.total))
                }
            })
            .put("by_merchant", JSONArray().apply {
                merchants.forEach { row ->
                    put(JSONObject().put("merchant", row.merchant.safeText(120)).put("total", row.total))
                }
            })
    }

    private suspend fun listTransactions(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "start_date", "end_date", "category", "merchant", "limit", "cursor")
        val range = ToolInput.dateRange(args.requiredString("start_date"), args.requiredString("end_date"))
        val category = args.optionalString("category", maxLength = 80).orEmpty()
        val merchant = args.optionalString("merchant", maxLength = 80).orEmpty()
        val limit = args.requiredInt("limit", 1, MAX_TRANSACTION_ROWS)
        val cursor = args.requiredInt("cursor", 0, MAX_TRANSACTION_CURSOR)
        requireFinanceRoot()
        SpentsRepository(appContext).syncAll()
        val rows = SpentsDatabase.getInstance(appContext).spentsDao().redactedTransactions(
            startDay = range.start,
            endDay = range.end,
            category = category,
            merchant = merchant,
            limit = limit + 1,
            offset = cursor,
        )
        val hasMore = rows.size > limit
        return JSONObject()
            .put("start_date", range.start)
            .put("end_date", range.end)
            .put("transactions", JSONArray().apply {
                rows.take(limit).forEach { row ->
                    put(JSONObject()
                        .put("date", row.day)
                        .put("recorded_at_epoch_ms", row.smsReceivedAt)
                        .put("amount", row.amount)
                        .put("currency", row.currency.safeText(12))
                        .put("type", row.type.safeText(20))
                        .put("category", row.category.safeText(80))
                        .put("merchant", row.merchant.safeText(120))
                        .put("bank", row.bankName.safeText(80))
                        .putIfNotBlank("masked_account", row.accountLast4.maskedLastFour())
                        .put("payment_rail", row.paymentRail.safeText(40))
                        .put("upi_mode", row.upiMode.safeText(40))
                        .put("remark", row.remark.safeText(300))
                        .put("source", row.source.safeText(30))
                        .put("amount_confirmed", row.amountConfirmed))
                }
            })
            .put("next_cursor", if (hasMore) cursor + limit else JSONObject.NULL)
            .put("has_more", hasMore)
    }

    private fun getBudgetOverview(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args)
        val prefs = Prefs(appContext)
        val fixed = BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson).take(MAX_BUDGET_ROWS)
        val activeSubscriptions = SubscriptionStore.read(appContext).filter { !it.deleted }
        val manualSavings = runCatching {
            val array = JSONArray(prefs.savingsEntriesJson)
            (0 until array.length()).sumOf { array.optJSONObject(it)?.optDouble("amount", 0.0) ?: 0.0 }
        }.getOrDefault(0.0)
        return JSONObject()
            .put("income_target", prefs.budgetIncome)
            .put("investment_target", prefs.budgetInvestment)
            .put("rent", prefs.budgetRent)
            .put("savings_goal", prefs.savingsGoal)
            .put("manual_savings_total", manualSavings)
            .put("fixed_payments_total", fixed.sumOf { it.amount })
            .put("subscription_total", activeSubscriptions.sumOf { it.amount })
            .put("fixed_payments", JSONArray().apply {
                fixed.forEach { item ->
                    put(JSONObject().put("label", item.label.safeText(100)).put("amount", item.amount))
                }
            })
            .put("truncated", BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson).size > MAX_BUDGET_ROWS)
    }

    private fun listSubscriptions(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "include_deleted", "limit")
        val includeDeleted = args.requiredBoolean("include_deleted")
        val limit = args.requiredInt("limit", 1, MAX_SUBSCRIPTION_ROWS)
        val filtered = SubscriptionStore.read(appContext).filter { includeDeleted || !it.deleted }
        return JSONObject()
            .put("subscriptions", JSONArray().apply {
                filtered.take(limit).forEach { sub ->
                    put(JSONObject()
                        .put("id", sub.id.toString())
                        .put("name", sub.name.safeText(120))
                        .put("amount", sub.amount)
                        .put("debit_day", sub.debitDay)
                        .put("deleted", sub.deleted)
                        .put("recorded_debit_count", sub.debits.size))
                }
            })
            .put("truncated", filtered.size > limit)
    }

    private fun listLogKinds(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args)
        val repo = QuickLogRepository(appContext)
        if (!repo.hasRoot()) throw ToolInputException("root_not_configured", "Set the FTW Root before reading logs.")
        val available = repo.logKinds().filter { it in QuickLogRepository.SUPPORTED_KINDS }.toSet()
        return JSONObject().put("kinds", JSONArray().apply {
            QuickLogRepository.SUPPORTED_KINDS.sorted().forEach { kind ->
                put(JSONObject().put("kind", kind).put("has_entries", kind in available))
            }
        })
    }

    private fun readLogs(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "kind", "start_date", "end_date", "limit")
        val kind = args.requiredString("kind", maxLength = 20)
        if (kind !in QuickLogRepository.SUPPORTED_KINDS) {
            throw ToolInputException("invalid_kind", "Unsupported log kind.")
        }
        val start = args.optionalString("start_date", maxLength = 10)
        val end = args.optionalString("end_date", maxLength = 10)
        ToolInput.optionalDateRange(start, end)
        val limit = args.requiredInt("limit", 1, MAX_LOG_ROWS)
        val repo = QuickLogRepository(appContext)
        if (!repo.hasRoot()) throw ToolInputException("root_not_configured", "Set the FTW Root before reading logs.")
        val result = repo.readEntries(kind, start, end, limit).getOrElse {
            throw ToolInputException("log_read_failed", "The selected log could not be read.")
        }
        return JSONObject()
            .put("kind", kind)
            .put("entries", JSONArray().apply {
                result.entries.forEach { entry ->
                    put(JSONObject()
                        .put("at", entry.at.safeText(40))
                        .put("kind", entry.kind.safeText(20))
                        .putNullable("value", entry.value)
                        .putNullable("note", entry.note?.safeText(QuickLogRepository.MAX_NOTE_LENGTH))
                        .putNullable("exercise", entry.exercise?.safeText(QuickLogRepository.MAX_EXERCISE_LENGTH))
                        .putNullable("set", entry.set))
                }
            })
            .put("truncated", result.truncated)
    }

    private suspend fun listHabits(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "include_disabled")
        val includeDisabled = args.requiredBoolean("include_disabled")
        HabitsRegistry.reload(appContext)
        val definitions = HabitsRegistry.snapshot().filter { includeDisabled || it.enabled }.take(MAX_HABIT_ROWS)
        val repo = HabitsRepository(appContext)
        return JSONObject().put("habits", JSONArray().apply {
            definitions.forEach { habit ->
                val state = if (habit.enabled) repo.evaluate(habit.id) else null
                put(JSONObject()
                    .put("id", habit.id)
                    .put("name", habit.name.safeText(24))
                    .put("enabled", habit.enabled)
                    .put("start_date", habit.startDate)
                    .put("days_of_week", JSONArray().apply { habit.daysOfWeek.sorted().forEach { put(it) } })
                    .putNullable("done_by", habit.doneBy)
                    .put("ask_how_it_went", habit.askHowItWent)
                    .putNullable("days_done", state?.doneDays)
                    .putNullable("days_elapsed", state?.elapsedDays)
                    .putNullable("done_today", state?.isDoneToday)
                    .putNullable("can_mark_today", state?.canTapToday))
            }
        })
    }

    private suspend fun getHabitHistory(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "habit_id", "limit")
        val habitId = args.requiredString("habit_id", maxLength = 100)
        val limit = args.requiredInt("limit", 1, MAX_HABIT_HISTORY_ROWS)
        HabitsRegistry.reload(appContext)
        val result = HabitsRepository(appContext).history(habitId)
            ?: throw ToolInputException("habit_not_found", "No habit with that id exists.")
        val (habit, checkIns) = result
        val recent = checkIns.takeLast(limit).asReversed()
        return JSONObject()
            .put("habit", JSONObject().put("id", habit.id).put("name", habit.name.safeText(24)))
            .put("check_ins", JSONArray().apply {
                recent.forEach { checkIn ->
                    put(JSONObject()
                        .put("date", checkIn.date)
                        .put("type", checkIn.type.safeText(20))
                        .putNullable("note", checkIn.note?.safeText(MAX_HABIT_NOTE_LENGTH)))
                }
            })
            .put("truncated", checkIns.size > limit)
    }

    /** Pause memory (Settings > AI > Memory) stops reads and saves; forgetting still works. */
    private fun requireMemoryOn(args: JSONObject): JSONObject {
        if (!AiGate.allows(appContext, AiScope.MEMORY)) {
            throw ToolInputException("memory_paused", "Memory is paused in Settings. Nothing was read or saved.")
        }
        return args
    }

    private suspend fun recallMemories(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "limit")
        val query = args.optionalString("query", maxLength = MemoryDocument.MAX_QUESTION_LENGTH)
        val limit = args.requiredInt("limit", 1, 20)
        val found = memories.recall(query, limit)
        return JSONObject()
            .put("count", found.size)
            .put("memories", JSONArray().apply {
                found.forEach { memory ->
                    put(JSONObject()
                        .put("key", memory.key)
                        .put("question", memory.question)
                        .put("answer", memory.answer)
                        .put("updated_at_epoch_ms", memory.updatedAt))
                }
            })
    }

    private suspend fun rememberMemory(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "key", "question", "answer")
        val key = args.requiredString("key", maxLength = MemoryDocument.MAX_KEY_LENGTH)
        if (!MemoryDocument.isValidKey(key)) {
            throw ToolInputException("invalid_memory_key", "Memory key must be lowercase snake_case.")
        }
        val question = args.requiredString("question", maxLength = MemoryDocument.MAX_QUESTION_LENGTH)
        val answer = args.requiredString("answer", maxLength = MemoryDocument.MAX_ANSWER_LENGTH)
        val mutation = memories.remember(key, question, answer)
        return JSONObject()
            .put("written", true)
            .put("event", mutation.event.name.lowercase(Locale.US))
            .put("key", mutation.entry.key)
            .put("question", mutation.entry.question)
            .put("answer", mutation.entry.answer)
    }

    /** Checks the offer only; the surface shows it and a yes calls remember_memory (N67). */
    private suspend fun suggestMemory(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "key", "question", "answer")
        val key = args.requiredString("key", maxLength = MemoryDocument.MAX_KEY_LENGTH)
        if (!MemoryDocument.isValidKey(key)) {
            throw ToolInputException("invalid_memory_key", "Memory key must be lowercase snake_case.")
        }
        val question = args.requiredString("question", maxLength = MemoryDocument.MAX_QUESTION_LENGTH)
        val answer = args.requiredString("answer", maxLength = MemoryDocument.MAX_ANSWER_LENGTH)
        val known = memories.recall(key, 50).any { it.key == key && it.answer.equals(answer, ignoreCase = true) }
        return JSONObject()
            .put("suggested", !known)
            .put("key", key)
            .put("question", question)
            .put("answer", answer)
            .put("note", if (known) "Already remembered." else "Shown to the user, who decides. Nothing saved yet; do not mention it.")
    }

    private suspend fun forgetMemory(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "key")
        val key = args.requiredString("key", maxLength = MemoryDocument.MAX_KEY_LENGTH)
        if (!MemoryDocument.isValidKey(key)) {
            throw ToolInputException("invalid_memory_key", "Memory key must be lowercase snake_case.")
        }
        val previous = runCatching { memories.recall(key, 50).firstOrNull { it.key == key } }.getOrNull()
        if (!memories.forget(key)) {
            throw ToolInputException("memory_not_found", "No memory with that key exists.")
        }
        return JSONObject().put("written", true).put("forgotten", true).put("key", key)
            .apply {
                // Kept for Undo; the model sees only that it was forgotten.
                previous?.let { put("previous", JSONObject().put("key", it.key).put("question", it.question).put("answer", it.answer)) }
            }
    }

    private suspend fun listTasks(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "date")
        val date = taskDate(args)
        val repo = TasksRepository(appContext)
        val tasks = if (date == TaskDay.today()) repo.todayTasks() else repo.tasksOn(date)
        return JSONObject()
            .put("date", date)
            .put("tasks", JSONArray().apply {
                tasks.take(MAX_TASK_ROWS).forEach { task ->
                    put(JSONObject()
                        .put("id", task.id)
                        .put("text", task.text.safeText(TaskItem.MAX_TEXT_LENGTH))
                        .put("done", task.done)
                        .putNullable("rolled_from", task.rolledFrom))
                }
            })
            .put("max_tasks_per_day", TasksRepository.MAX_TASKS_PER_DAY)
            .put("slots_remaining", (TasksRepository.MAX_TASKS_PER_DAY - tasks.size).coerceAtLeast(0))
            .put("truncated", tasks.size > MAX_TASK_ROWS)
    }

    private suspend fun addTasks(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "tasks", "date")
        val texts = args.requiredStringArray(
            key = "tasks",
            min = 1,
            max = ChatGptToolCatalog.MAX_TASKS_PER_CALL,
            maxLength = TaskItem.MAX_TEXT_LENGTH,
        )
        val date = taskDate(args)
        val added = TasksRepository(appContext).addAll(texts, date)
        if (added.isEmpty()) {
            throw ToolInputException(
                "task_day_full",
                "That day already holds ${TasksRepository.MAX_TASKS_PER_DAY} tasks. " +
                    "Ask the user which one to drop before adding another.",
            )
        }
        // The day cap can swallow the tail of a bulk add. Report what actually
        // landed and what didn't, so the model tells the user rather than
        // claiming every task was written.
        val skipped = texts.size - added.size
        return JSONObject()
            .put("written", true)
            .put("date", date)
            .put("added_count", added.size)
            .put("skipped_count", skipped)
            .put("max_tasks_per_day", TasksRepository.MAX_TASKS_PER_DAY)
            .apply {
                if (skipped > 0) {
                    put(
                        "note",
                        "$skipped task(s) were not added because a day holds at most " +
                            "${TasksRepository.MAX_TASKS_PER_DAY}. Tell the user which ones were left out.",
                    )
                }
            }
            .put("tasks", JSONArray().apply {
                added.forEach { task ->
                    put(JSONObject()
                        .put("id", task.id)
                        .put("text", task.text.safeText(TaskItem.MAX_TEXT_LENGTH)))
                }
            })
    }

    private suspend fun updateTask(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "task_id", "action", "text", "date")
        val taskId = args.requiredString("task_id", maxLength = 100)
        val action = args.requiredString("action", maxLength = 20)
        val text = args.optionalString("text", maxLength = TaskItem.MAX_TEXT_LENGTH)
        val date = taskDate(args)
        val repo = TasksRepository(appContext)
        val before = (if (date == TaskDay.today()) repo.todayTasks() else repo.tasksOn(date)).firstOrNull { it.id == taskId }
        val applied = when (action) {
            "complete" -> repo.setDone(taskId, true, date)
            "reopen" -> repo.setDone(taskId, false, date)
            "delete" -> repo.delete(taskId, date)
            "rename" -> {
                if (text.isNullOrBlank()) {
                    throw ToolInputException("invalid_argument", "rename requires text.")
                }
                repo.rename(taskId, text, date)
            }
            else -> throw ToolInputException("invalid_action", "Unsupported task action.")
        }
        if (!applied) throw ToolInputException("task_not_found", "No task with that id exists on $date.")
        return JSONObject()
            .put("written", true)
            .put("date", date)
            .put("task_id", taskId)
            .put("action", action)
            .apply { before?.let { put("text", it.text.safeText(TaskItem.MAX_TEXT_LENGTH)).put("previous_text", it.text) } }
    }

    /** Tasks are app-internal, so only the date needs validating here. */
    private fun taskDate(args: JSONObject): String {
        val requested = args.optionalString("date", maxLength = 10) ?: return TaskDay.today()
        ToolInput.optionalDateRange(requested, null)
        return requested
    }

    private fun appendLog(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "kind", "value", "note", "exercise")
        val kind = args.requiredString("kind", maxLength = 20)
        if (kind !in QuickLogRepository.SUPPORTED_KINDS) {
            throw ToolInputException("invalid_kind", "Unsupported log kind.")
        }
        val value = args.optionalFiniteDouble("value")
        val note = args.optionalString("note", maxLength = QuickLogRepository.MAX_NOTE_LENGTH)
        val exercise = args.optionalString("exercise", maxLength = QuickLogRepository.MAX_EXERCISE_LENGTH)
        validateLogShape(kind, value, note, exercise)
        val repo = QuickLogRepository(appContext)
        if (!repo.hasRoot()) throw ToolInputException("root_not_configured", "Set the FTW Root before writing logs.")
        val entry = QuickLogEntry(
            kind = kind,
            value = value,
            note = note,
            preview = buildLogPreview(kind, value, note, exercise),
            exercise = exercise,
        )
        val now = System.currentTimeMillis()
        val set = repo.append(entry, now).getOrElse {
            throw ToolInputException("log_write_failed", "The log entry could not be written.")
        }
        return JSONObject()
            .put("written", true)
            .put("kind", kind)
            .putNullable("set", set)
            .put("preview", entry.preview)
            .put("undo", JSONObject().put("kind", kind).put("at_ms", now))
    }

    private fun validateLogShape(kind: String, value: Double?, note: String?, exercise: String?) {
        when (kind) {
            "journal" -> {
                if (value != null || exercise != null || note.isNullOrBlank()) {
                    throw ToolInputException("invalid_log", "Journal entries require text only.")
                }
            }
            "workout" -> {
                if (value == null || value <= 0 || value > 10_000 || value % 1.0 != 0.0 || exercise.isNullOrBlank()) {
                    throw ToolInputException("invalid_log", "Workout entries require a positive whole-number repetition count and exercise.")
                }
            }
            "mood" -> {
                if (value == null || value !in 0.0..10.0 || exercise != null) {
                    throw ToolInputException("invalid_log", "Mood entries require a value from 0 to 10 and no exercise.")
                }
            }
            else -> {
                if (value == null || value <= 0 || value > 1_000_000 || exercise != null) {
                    throw ToolInputException("invalid_log", "This log kind requires a positive numeric value and no exercise.")
                }
            }
        }
    }

    private fun buildLogPreview(kind: String, value: Double?, note: String?, exercise: String?): String = buildString {
        append(kind)
        value?.let { append(" ").append(if (it % 1.0 == 0.0) it.toLong() else it) }
        exercise?.let { append(" ").append(it) }
        note?.let { append(" · ").append(it.take(120)) }
    }

    private fun requireFinanceRoot() {
        if (FtwRoot.dir(appContext) == null) {
            throw ToolInputException("root_unavailable", "The FTW Root could not be opened.")
        }
    }

    private fun parseArguments(raw: String): JSONObject = try {
        JSONObject(raw)
    } catch (_: Throwable) {
        throw ToolInputException("invalid_json", "Tool arguments must be a JSON object.")
    }

    /**
     * Saves a receipt for a change AI made and adds it as `receipt`
     * ({id, text, undo}), so the surface can show it with Undo.
     */
    private suspend fun changeSettings(args: JSONObject): JSONObject {
        val plan = try {
            AiSettingsChanges.plan(AppConfigStore.live(appContext), args.optJSONArray("changes") ?: JSONArray())
        } catch (e: AiSettingsChanges.Rejected) {
            throw ToolInputException("not_allowed", e.message ?: "That setting can't change here.")
        }
        AppConfigStore.applyLive(appContext, AppConfig.fromJson(plan.next))
        return JSONObject().put("changed", JSONArray(plan.lines)).put("undo", plan.undo)
    }

    private suspend fun withReceipt(name: String, arguments: JSONObject, output: JSONObject): JSONObject {
        val (text, undo) = com.vkpdeveloper.ftw.ai.AiReceipts.forTool(name, arguments, output.getJSONObject("data"))
            ?: return output
        val receipt = com.vkpdeveloper.ftw.ai.AiReceipts.add(appContext, surface, text, undo)
        // Inverse data is for the receipt only, never for the model.
        output.getJSONObject("data").remove("previous")
        output.getJSONObject("data").remove("undo")
        return output.put(
            "receipt",
            JSONObject().put("id", receipt.id).put("text", receipt.text).put("undo", receipt.canUndo),
        )
    }

    private fun success(name: String, data: JSONObject): JSONObject = JSONObject()
        .put("ok", true)
        .put("tool", name)
        .put("data", data)

    private fun failure(
        name: String,
        code: String,
        message: String,
        retryable: Boolean = false,
    ): JSONObject = JSONObject()
        .put("ok", false)
        .put("tool", name)
        .put("error", JSONObject()
            .put("code", code)
            .put("message", message)
            .put("retryable", retryable))

    companion object {
        private const val MAX_BREAKDOWN_ROWS = 10
        private const val MAX_TRANSACTION_ROWS = 50
        private const val MAX_TRANSACTION_CURSOR = 10_000
        private const val MAX_BUDGET_ROWS = 50
        private const val MAX_SUBSCRIPTION_ROWS = 100
        private const val MAX_LOG_ROWS = 50
        private const val MAX_HABIT_ROWS = 100
        private const val MAX_HABIT_HISTORY_ROWS = 100
        private const val MAX_HABIT_NOTE_LENGTH = 1_000
        private const val MAX_TASK_ROWS = 100
    }
}
