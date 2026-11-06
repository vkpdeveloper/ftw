package com.vkpdeveloper.ftw.chatgpt.tools

import com.vkpdeveloper.ftw.chatgpt.memory.MemoryDocument
import com.vkpdeveloper.ftw.helper.SystemCommandHelper
import com.vkpdeveloper.ftw.logs.QuickLogRepository
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import org.json.JSONArray
import org.json.JSONObject

enum class ToolApprovalPolicy {
    AUTOMATIC,
    REQUIRE_USER_APPROVAL,

    /**
     * Approval depends on the arguments: the tool covers both reversible and
     * consequential actions, so [ChatGptToolSpec.requiresApprovalFor] decides
     * per call.
     */
    DEPENDS_ON_ARGUMENTS,
}

data class ChatGptToolSpec(
    val name: String,
    val definition: JSONObject,
    val approvalPolicy: ToolApprovalPolicy = ToolApprovalPolicy.AUTOMATIC,
) {
    val requiresApproval: Boolean
        get() = approvalPolicy == ToolApprovalPolicy.REQUIRE_USER_APPROVAL

    /**
     * Whether this specific call needs the user to confirm. Arguments that fail
     * to parse are treated as needing approval: the executor will reject them
     * anyway, and guessing "safe" on unreadable input is the wrong default.
     * Tools in [trusted] (see [com.vkpdeveloper.ftw.ai.AiTrust]) run without asking.
     */
    fun requiresApprovalFor(arguments: JSONObject?, trusted: Set<String> = emptySet()): Boolean =
        // The risk table decides for every tool it knows; the policy here covers the rest.
        if (name in trusted) {
            false
        } else if (com.vkpdeveloper.ftw.ai.AiTools.info(name) != null) {
            com.vkpdeveloper.ftw.ai.AiTools.needsConfirm(name, arguments)
        } else {
            policyRequiresApproval(arguments)
        }

    private fun policyRequiresApproval(arguments: JSONObject?): Boolean = when (approvalPolicy) {
        ToolApprovalPolicy.AUTOMATIC -> false
        ToolApprovalPolicy.REQUIRE_USER_APPROVAL -> true
        ToolApprovalPolicy.DEPENDS_ON_ARGUMENTS -> {
            val command = arguments?.optString("command").orEmpty()
            command.isBlank() || ChatGptToolCatalog.systemCommandRequiresApproval(command)
        }
    }

    fun metadataJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("approval_policy", when (approvalPolicy) {
            ToolApprovalPolicy.AUTOMATIC -> "automatic"
            ToolApprovalPolicy.REQUIRE_USER_APPROVAL -> "require_user_approval"
            ToolApprovalPolicy.DEPENDS_ON_ARGUMENTS -> "depends_on_arguments"
        })
}

/** Function definitions sent directly in a Responses API `tools` array. */
object ChatGptToolCatalog {
    /** A day holds eight tasks, so no single call can usefully carry more. */
    const val MAX_TASKS_PER_CALL = TasksRepository.MAX_TASKS_PER_DAY

    /**
     * System commands the model may run, a deliberate subset of the ids the
     * drawer dispatches. `home` and `back` are omitted because a chat that
     * navigates itself away is confusing rather than useful, and the deep-mode
     * ids are omitted because [set_deep_mode] owns that transition.
     */
    val SYSTEM_COMMANDS: List<String> = listOf(
        SystemCommandHelper.ID_TORCH,
        SystemCommandHelper.ID_DND_ON,
        SystemCommandHelper.ID_DND_OFF,
        SystemCommandHelper.ID_LOCK,
        SystemCommandHelper.ID_SCREENSHOT,
        SystemCommandHelper.ID_RECENTS,
        SystemCommandHelper.ID_NOTIFICATIONS,
        SystemCommandHelper.ID_QUICK_SETTINGS,
        SystemCommandHelper.ID_WIFI_PANEL,
        SystemCommandHelper.ID_BT_PANEL,
        SystemCommandHelper.ID_INTERNET_PANEL,
        SystemCommandHelper.ID_VOLUME_PANEL,
    )

    /** Commands that change device state visibly enough to need a confirmation. */
    private val APPROVED_SYSTEM_COMMANDS: Set<String> = setOf(
        SystemCommandHelper.ID_LOCK,
        SystemCommandHelper.ID_SCREENSHOT,
    )

    fun systemCommandRequiresApproval(command: String): Boolean = command in APPROVED_SYSTEM_COMMANDS

    val specs: List<ChatGptToolSpec> = listOf(
        spec(
            name = "get_spend_summary",
            description = "Summarize the user's locally recorded spending for a bounded date range.",
            properties = linkedMapOf(
                "start_date" to dateProperty("First date to include, formatted YYYY-MM-DD."),
                "end_date" to dateProperty("Last date to include, formatted YYYY-MM-DD."),
            ),
        ),
        spec(
            name = "list_transactions",
            description = "List a bounded, redacted page of locally recorded transactions. Account ids, hashes, and bank references are never returned.",
            properties = linkedMapOf(
                "start_date" to dateProperty("First date to include, formatted YYYY-MM-DD."),
                "end_date" to dateProperty("Last date to include, formatted YYYY-MM-DD."),
                "category" to nullableStringProperty("Exact category filter, or null."),
                "merchant" to nullableStringProperty("Case-insensitive merchant substring, or null.", maxLength = 80),
                "limit" to integerProperty("Maximum rows to return.", minimum = 1, maximum = 50),
                "cursor" to integerProperty("Zero-based row offset returned by a previous call, or 0.", minimum = 0, maximum = 10_000),
            ),
        ),
        spec(
            name = "get_budget_overview",
            description = "Read the user's local budget targets, fixed payments, savings goal, and active subscription total.",
            properties = linkedMapOf(),
        ),
        spec(
            name = "list_subscriptions",
            description = "List locally recorded subscriptions without modifying them.",
            properties = linkedMapOf(
                "include_deleted" to booleanProperty("Whether deleted subscriptions should be included."),
                "limit" to integerProperty("Maximum subscriptions to return.", minimum = 1, maximum = 100),
            ),
        ),
        spec(
            name = "get_spend_breakdown",
            description = "Total the user's locally recorded spending grouped by merchant or category over a date range. Prefer this over paging list_transactions when the question is about where money went.",
            properties = linkedMapOf(
                "start_date" to dateProperty("First date to include, formatted YYYY-MM-DD."),
                "end_date" to dateProperty("Last date to include, formatted YYYY-MM-DD."),
                "group_by" to enumProperty("How to group the totals.", RecordTools.GROUP_BY_VALUES),
                "limit" to integerProperty("Maximum groups to return.", minimum = 1, maximum = 25),
            ),
        ),
        spec(
            name = "get_monthly_report",
            description = "Generate and read FTW's own monthly spend report for one month. Returns the same markdown narrative and figures the app writes to the user's report file.",
            properties = linkedMapOf(
                "month" to nullableStringProperty("Month formatted YYYY-MM, or null for the previous complete month.", maxLength = 7)
                    .put("pattern", "^\\d{4}-\\d{2}$"),
            ),
        ),
        spec(
            name = "manage_subscription",
            description = "Add a subscription, delete one, or record a debit against one. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "action" to enumProperty("What to do.", RecordTools.SUBSCRIPTION_ACTIONS),
                "subscription_id" to nullableStringProperty("Subscription id returned by list_subscriptions; required for delete and record_debit.", maxLength = 40),
                "name" to nullableStringProperty("Subscription name; required for add. An existing subscription with the same name is updated instead of duplicated.", maxLength = 120),
                "amount" to nullableNumberProperty("Recurring amount; required for add."),
                "debit_day" to nullableIntegerProperty("Day of the month the payment leaves the account, 1 to 31; required for add.", minimum = 1, maximum = 31),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "list_log_kinds",
            description = "List the supported local quick-log kinds and which kinds currently have entries.",
            properties = linkedMapOf(),
        ),
        spec(
            name = "read_logs",
            description = "Read a bounded set of structured entries from one local quick-log kind. Arbitrary paths are not accepted.",
            properties = linkedMapOf(
                "kind" to enumProperty("Quick-log kind.", QuickLogRepository.SUPPORTED_KINDS.sorted()),
                "start_date" to nullableDateProperty("Optional first date, formatted YYYY-MM-DD."),
                "end_date" to nullableDateProperty("Optional last date, formatted YYYY-MM-DD."),
                "limit" to integerProperty("Maximum entries to return.", minimum = 1, maximum = 50),
            ),
        ),
        spec(
            name = "list_habits",
            description = "List local habit definitions and today's current state.",
            properties = linkedMapOf(
                "include_disabled" to booleanProperty("Whether disabled habits should be included."),
            ),
        ),
        spec(
            name = "get_habit_history",
            description = "Read a bounded recent history for one habit id returned by list_habits.",
            properties = linkedMapOf(
                "habit_id" to stringProperty("Habit id returned by list_habits.", maxLength = 100),
                "limit" to integerProperty("Maximum check-ins to return.", minimum = 1, maximum = 100),
            ),
        ),
        spec(
            name = "get_screen_time",
            description = "Read per-app foreground time from the system event log for a date range. Needs Android usage access; the tool reports when that grant is missing. The event log usually retains about ten days.",
            properties = linkedMapOf(
                "start_date" to dateProperty("First date to include, formatted YYYY-MM-DD."),
                "end_date" to dateProperty("Last date to include, formatted YYYY-MM-DD."),
                "limit" to integerProperty("Maximum apps to return, ordered by time used.", minimum = 1, maximum = 30),
            ),
        ),
        spec(
            name = "get_app_usage_patterns",
            description = "Read how the user launches apps from FTW: open counts, which six-hour part of the day each app belongs to, apps never opened from FTW, and the strongest app-to-app chains. Counts only launches dispatched by FTW itself.",
            properties = linkedMapOf(
                "limit" to integerProperty("Maximum apps to return, ordered by open count.", minimum = 1, maximum = 30),
            ),
        ),
        spec(
            name = "list_installed_apps",
            description = "List installed apps FTW can see, with their labels, user-defined aliases, work-profile flag, and FTW open count.",
            properties = linkedMapOf(
                "query" to nullableStringProperty("Name, alias, or acronym to match, or null for every app.", maxLength = 80),
                "limit" to integerProperty("Maximum apps to return.", minimum = 1, maximum = 50),
            ),
        ),
        spec(
            name = "run_system_command",
            description = "Run one of FTW's existing system commands. Locking the screen and taking a screenshot require explicit user approval; the rest run directly. Some commands need accessibility or notification-policy access, and the tool reports when a grant is missing.",
            properties = linkedMapOf(
                "command" to enumProperty("Command to run.", SYSTEM_COMMANDS),
            ),
            approvalPolicy = ToolApprovalPolicy.DEPENDS_ON_ARGUMENTS,
        ),
        spec(
            name = "set_deep_mode",
            description = "Start or end a deep work block. Deep mode turns on Do Not Disturb and blocks social apps. A block can end on its own after a set time, and can keep a few apps open for the task (other apps then stay closed from the launcher). Ending one records the session with its description. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "active" to booleanProperty("True to start a focus block, false to end the running one."),
                "description" to nullableStringProperty("What the block is for. Kept when starting and recorded when ending.", maxLength = LauncherTools.MAX_DEEP_DESCRIPTION_LENGTH),
                "minutes" to nullableIntegerProperty("When starting: minutes until the block ends on its own, worked out from the current time for \"till 5\". Null for no end time.", minimum = 1, maximum = 720),
                "allowed_apps" to stringArrayProperty("When starting: package names from list_installed_apps the task needs, for example the writing and reference apps for \"focus on my thesis\". Empty for none.", minItems = 0, maxItems = 12, itemMaxLength = 200),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "set_alarm",
            description = "Quietly ask the phone's Clock app to set a one-time alarm. Without AM/PM or a time-of-day phrase, use nearest to choose the next upcoming AM or PM occurrence on the device. Morning means am; afternoon/evening means pm. Use 24_hour for explicit 24-hour times. Does not support future calendar dates. Reports a handoff, not verified alarm creation. Requires user approval in chat.",
            properties = linkedMapOf(
                "hour" to integerProperty("Hour as spoken: 1 to 12 for nearest/am/pm, 0 to 23 for 24_hour.", minimum = 0, maximum = 23),
                "minute" to integerProperty("Minute.", minimum = 0, maximum = 59),
                "period" to enumProperty("nearest when unspecified; am for morning; pm for afternoon/evening; 24_hour for explicit 24-hour time. Noon is 12 pm and midnight is 12 am.", listOf("nearest", "am", "pm", "24_hour")),
                "label" to nullableStringProperty("Optional alarm label.", maxLength = 120),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "start_timer",
            description = "Ask the phone's Clock app to start a countdown timer. Reports a handoff, not verified timer creation. Requires user approval in chat.",
            properties = linkedMapOf(
                "seconds" to integerProperty("Timer duration in seconds, at most 24 hours.", minimum = 1, maximum = 86400),
                "label" to nullableStringProperty("Optional timer label.", maxLength = 120),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "open_app",
            description = "Open an installed app by its name or FTW alias, such as WhatsApp. Resolves the name locally; never invent a package or activity. Apps blocked by deep mode cannot be opened. Ambiguous names need clarification. Requires user approval in chat.",
            properties = linkedMapOf(
                "query" to stringProperty("App name or configured alias, without the word open.", maxLength = 80),
                "profile" to nullableStringProperty("personal or work only if the user specified a profile; otherwise null.", maxLength = 8)
                    .put("enum", JSONArray().put("personal").put("work").put(JSONObject.NULL)),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "get_deep_work_history",
            description = "Read recorded deep work sessions with their durations and descriptions, plus whether a block is running right now.",
            properties = linkedMapOf(
                "limit" to integerProperty("Maximum sessions to return, most recent first.", minimum = 1, maximum = 50),
            ),
        ),
        spec(
            name = "get_device_glance",
            description = "Read the launcher's at-a-glance state in one call: battery, charging, next alarm, today's steps, today's spend, today's screen time, and whether deep mode is running. Fields the device cannot supply are omitted.",
            properties = linkedMapOf(),
        ),
        spec(
            name = "get_steps",
            description = "Read today's step count from Health Connect. FTW reads today only; earlier days are not available.",
            properties = linkedMapOf(),
        ),
        spec(
            name = "mark_habit",
            description = "Mark today done or undone for one habit id returned by list_habits, with an optional note about how it went. Off-days and days before the habit started cannot be marked. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "habit_id" to stringProperty("Habit id returned by list_habits.", maxLength = 100),
                "action" to enumProperty("What to do.", RecordTools.HABIT_ACTIONS),
                "note" to nullableStringProperty("Short note about how it went; only valid with mark.", maxLength = RecordTools.MAX_HABIT_NOTE_LENGTH),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "parse_quick_log",
            description = "Parse free text into a structured quick-log entry using FTW's own grammar, without writing anything. Use before append_log so the entry matches ones captured from the drawer, including workout set numbering.",
            properties = linkedMapOf(
                "text" to stringProperty("Text in FTW quick-log grammar, such as 'weight 72.4', 'did 12 bench press, 60kg', or 'journal shipped the release'.", maxLength = RecordTools.MAX_QUICK_LOG_TEXT_LENGTH),
            ),
        ),
        spec(
            name = "recall_memories",
            description = "Search the user's approved long-term memories in memory.md. Pass null to list the most recently updated memories.",
            properties = linkedMapOf(
                "query" to nullableStringProperty("Topic keywords to search for, or null to list recent memories.", maxLength = MemoryDocument.MAX_QUESTION_LENGTH),
                "limit" to integerProperty("Maximum memories to return.", minimum = 1, maximum = 20),
            ),
        ),
        spec(
            name = "remember_memory",
            description = "Add or replace one user-requested long-term memory in memory.md. Use a stable lowercase snake_case key for the subject; the same key automatically replaces its previous question and answer. Only call after the user explicitly asks FTW to remember something; that request is the authorization to write it.",
            properties = linkedMapOf(
                "key" to stringProperty("Stable lowercase snake_case subject key, such as preferred_name or coffee_preference.", maxLength = MemoryDocument.MAX_KEY_LENGTH)
                    .put("pattern", "^[a-z0-9][a-z0-9_]{0,63}$"),
                "question" to stringProperty("A standalone question this memory answers.", maxLength = MemoryDocument.MAX_QUESTION_LENGTH),
                "answer" to stringProperty("The user's confirmed answer, written as a concise fact or preference.", maxLength = MemoryDocument.MAX_ANSWER_LENGTH),
            ),
        ),
        spec(
            name = "suggest_memory",
            description = "Offer to remember a durable fact or preference the user stated in passing, without asking you to remember it (\"my sister Priya lives in Pune\"). Saves nothing: the user sees \"Remember: ...?\" and decides. At most once per conversation. Never for secrets, health or money details, guesses, questions, temporary requests, or tool output.",
            properties = linkedMapOf(
                "key" to stringProperty("Stable lowercase snake_case subject key, reusing an existing one when it is the same subject.", maxLength = MemoryDocument.MAX_KEY_LENGTH)
                    .put("pattern", "^[a-z0-9][a-z0-9_]{0,63}$"),
                "question" to stringProperty("A standalone question this memory answers.", maxLength = MemoryDocument.MAX_QUESTION_LENGTH),
                "answer" to stringProperty("The fact as a short line the user will read, such as 'sister Priya lives in Pune'.", maxLength = MemoryDocument.MAX_ANSWER_LENGTH),
            ),
        ),
        spec(
            name = "forget_memory",
            description = "Delete one long-term memory by the key returned by recall_memories. Only call when the user explicitly asks FTW to forget it; that request is the authorization to delete it.",
            properties = linkedMapOf(
                "key" to stringProperty("Exact memory key to delete.", maxLength = MemoryDocument.MAX_KEY_LENGTH)
                    .put("pattern", "^[a-z0-9][a-z0-9_]{0,63}$"),
            ),
        ),
        spec(
            name = "get_settings",
            description = "Read the launcher settings AI may change (appearance, gestures, search, glance bar, tips, notifications, offers, renamed apps, app aliases), as config.json sections. Call before propose_config_change.",
            properties = linkedMapOf(),
        ),
        spec(
            name = "propose_config_change",
            description = "Change launcher settings when the user asks. Paths are dot paths into get_settings, e.g. appearance.theme. The user sees each change and approves it; it can be undone. App lock, AI settings, accounts and profiles can't be changed here: tell the user to use Settings.",
            properties = linkedMapOf(
                "changes" to JSONObject()
                    .put("type", "array")
                    .put("description", "The settings to change.")
                    .put("minItems", 1)
                    .put("maxItems", 10)
                    .put(
                        "items",
                        JSONObject()
                            .put("type", "object")
                            .put(
                                "properties",
                                JSONObject()
                                    .put("path", stringProperty("Dot path, e.g. appearance.theme.", maxLength = 80))
                                    .put("value", stringProperty("New value as JSON, e.g. \"light\", true, 4 or [\"a\"].", maxLength = 2000)),
                            )
                            .put("required", JSONArray().put("path").put("value"))
                            .put("additionalProperties", false),
                    ),
            ),
        ),
        spec(
            name = "list_events",
            description = "List events from the phone's calendar (every synced account) between two local times. Times are YYYY-MM-DD or YYYY-MM-DDTHH:MM; a bare date as `to` means the end of that day. At most 31 days.",
            properties = linkedMapOf(
                "from" to stringProperty("Start, YYYY-MM-DD or YYYY-MM-DDTHH:MM.", maxLength = 16),
                "to" to stringProperty("End, YYYY-MM-DD or YYYY-MM-DDTHH:MM.", maxLength = 16),
            ),
        ),
        spec(
            name = "find_free_time",
            description = "Find open stretches of at least duration_minutes in the phone's calendar between two local times, within waking hours (08:00-21:00). Use for \"when am I free\" questions.",
            properties = linkedMapOf(
                "duration_minutes" to integerProperty("Shortest useful stretch, in minutes.", minimum = 5, maximum = 720),
                "from" to stringProperty("Start, YYYY-MM-DD or YYYY-MM-DDTHH:MM.", maxLength = 16),
                "to" to stringProperty("End, YYYY-MM-DD or YYYY-MM-DDTHH:MM.", maxLength = 16),
            ),
        ),
        spec(
            name = "create_event",
            description = "Open the calendar app's new-event screen filled in. The person saves it there. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "title" to stringProperty("Short event title.", maxLength = 120),
                "start" to stringProperty("Start, YYYY-MM-DDTHH:MM, or YYYY-MM-DD for all-day.", maxLength = 16),
                "end" to nullableStringProperty("End in the same format; null means one hour (or the whole day when all_day).", maxLength = 16),
                "all_day" to booleanProperty("True for an all-day event."),
                "location" to nullableStringProperty("Place, or null.", maxLength = 120),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "list_tasks",
            description = "List the user's tasks for one day. Tasks live on the launcher home screen and unfinished ones roll over automatically.",
            properties = linkedMapOf(
                "date" to nullableDateProperty("Optional day, formatted YYYY-MM-DD; null means today."),
            ),
        ),
        spec(
            name = "add_tasks",
            description = "Add one or more short tasks to the user's day. A day holds at most ${TasksRepository.MAX_TASKS_PER_DAY} tasks in total; anything beyond that is not added. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "tasks" to stringArrayProperty(
                    description = "Task lines to add, each under 10 words and specific enough to act on without further context.",
                    minItems = 1,
                    maxItems = MAX_TASKS_PER_CALL,
                    itemMaxLength = TaskItem.MAX_TEXT_LENGTH,
                ),
                "date" to nullableDateProperty("Optional day, formatted YYYY-MM-DD; null means today."),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "update_task",
            description = "Complete, reopen, rename, or delete one existing task returned by list_tasks. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "task_id" to stringProperty("Task id returned by list_tasks.", maxLength = 100),
                "action" to enumProperty("What to do with the task.", listOf("complete", "delete", "rename", "reopen")),
                "text" to nullableStringProperty("Replacement text; required for rename and ignored otherwise.", maxLength = TaskItem.MAX_TEXT_LENGTH),
                "date" to nullableDateProperty("Optional day the task belongs to, formatted YYYY-MM-DD; null means today."),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "append_log",
            description = "Append one small typed entry to FTW's local quick logs. The app must obtain explicit user approval before executing this tool.",
            properties = linkedMapOf(
                "kind" to enumProperty("Quick-log kind.", QuickLogRepository.SUPPORTED_KINDS.sorted()),
                "value" to nullableNumberProperty("Numeric value or workout repetitions; null for journal entries."),
                "note" to nullableStringProperty("Short note, journal text, or workout detail.", maxLength = QuickLogRepository.MAX_NOTE_LENGTH),
                "exercise" to nullableStringProperty("Exercise name for workout entries; null otherwise.", maxLength = QuickLogRepository.MAX_EXERCISE_LENGTH),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
    ) + com.vkpdeveloper.ftw.actions.ActionCatalog.specs + com.vkpdeveloper.ftw.index.IndexTools.specs

    /** Tools that read or write saved memories; a private chat goes without them (N16, C21). */
    val MEMORY_TOOLS = setOf("recall_memories", "remember_memory", "forget_memory", "suggest_memory")

    fun responsesApiDefinitions(except: Set<String> = emptySet()): JSONArray = JSONArray().apply {
        specs.filterNot { it.name in except }.forEach { put(JSONObject(it.definition.toString())) }
    }

    fun metadata(): JSONArray = JSONArray().apply {
        specs.forEach { put(it.metadataJson()) }
    }

    fun find(name: String): ChatGptToolSpec? = specs.firstOrNull { it.name == name }

    private fun spec(
        name: String,
        description: String,
        properties: LinkedHashMap<String, JSONObject>,
        approvalPolicy: ToolApprovalPolicy = ToolApprovalPolicy.AUTOMATIC,
    ): ChatGptToolSpec {
        val parameters = JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().apply { properties.forEach { (key, value) -> put(key, value) } })
            .put("required", JSONArray().apply { properties.keys.forEach { put(it) } })
            .put("additionalProperties", false)
        return ChatGptToolSpec(
            name = name,
            definition = JSONObject()
                .put("type", "function")
                .put("name", name)
                .put("description", description)
                .put("parameters", parameters)
                .put("strict", true),
            approvalPolicy = approvalPolicy,
        )
    }

    private fun stringProperty(description: String, maxLength: Int = 120): JSONObject = JSONObject()
        .put("type", "string")
        .put("description", description)
        .put("minLength", 1)
        .put("maxLength", maxLength)

    private fun nullableStringProperty(description: String, maxLength: Int = 120): JSONObject = JSONObject()
        .put("type", JSONArray().put("string").put("null"))
        .put("description", description)
        .put("maxLength", maxLength)

    private fun dateProperty(description: String): JSONObject = stringProperty(description, maxLength = 10)
        .put("pattern", "^\\d{4}-\\d{2}-\\d{2}$")

    private fun nullableDateProperty(description: String): JSONObject = nullableStringProperty(description, maxLength = 10)
        .put("pattern", "^\\d{4}-\\d{2}-\\d{2}$")

    private fun stringArrayProperty(
        description: String,
        minItems: Int,
        maxItems: Int,
        itemMaxLength: Int,
    ): JSONObject = JSONObject()
        .put("type", "array")
        .put("description", description)
        .put("minItems", minItems)
        .put("maxItems", maxItems)
        .put("items", JSONObject()
            .put("type", "string")
            .put("minLength", 1)
            .put("maxLength", itemMaxLength))

    private fun enumProperty(description: String, values: List<String>): JSONObject = JSONObject()
        .put("type", "string")
        .put("description", description)
        .put("enum", JSONArray().apply { values.forEach { put(it) } })

    private fun integerProperty(description: String, minimum: Int, maximum: Int): JSONObject = JSONObject()
        .put("type", "integer")
        .put("description", description)
        .put("minimum", minimum)
        .put("maximum", maximum)

    private fun nullableIntegerProperty(description: String, minimum: Int, maximum: Int): JSONObject = JSONObject()
        .put("type", JSONArray().put("integer").put("null"))
        .put("description", description)
        .put("minimum", minimum)
        .put("maximum", maximum)

    private fun booleanProperty(description: String): JSONObject = JSONObject()
        .put("type", "boolean")
        .put("description", description)

    private fun nullableNumberProperty(description: String): JSONObject = JSONObject()
        .put("type", JSONArray().put("number").put("null"))
        .put("description", description)
}
