package com.vkpdeveloper.ftw.chatgpt.tools

import com.vkpdeveloper.ftw.chatgpt.memory.MemoryDocument
import com.vkpdeveloper.ftw.logs.QuickLogRepository
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import org.json.JSONArray
import org.json.JSONObject

enum class ToolApprovalPolicy {
    AUTOMATIC,
    REQUIRE_USER_APPROVAL,
}

data class ChatGptToolSpec(
    val name: String,
    val definition: JSONObject,
    val approvalPolicy: ToolApprovalPolicy = ToolApprovalPolicy.AUTOMATIC,
) {
    val requiresApproval: Boolean
        get() = approvalPolicy == ToolApprovalPolicy.REQUIRE_USER_APPROVAL

    fun metadataJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("approval_policy", when (approvalPolicy) {
            ToolApprovalPolicy.AUTOMATIC -> "automatic"
            ToolApprovalPolicy.REQUIRE_USER_APPROVAL -> "require_user_approval"
        })
}

/** Function definitions sent directly in a Responses API `tools` array. */
object ChatGptToolCatalog {
    /** A day holds eight tasks, so no single call can usefully carry more. */
    const val MAX_TASKS_PER_CALL = TasksRepository.MAX_TASKS_PER_DAY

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
            name = "recall_memories",
            description = "Search the user's approved long-term memories in memory.md. Pass null to list the most recently updated memories.",
            properties = linkedMapOf(
                "query" to nullableStringProperty("Topic keywords to search for, or null to list recent memories.", maxLength = MemoryDocument.MAX_QUESTION_LENGTH),
                "limit" to integerProperty("Maximum memories to return.", minimum = 1, maximum = 20),
            ),
        ),
        spec(
            name = "remember_memory",
            description = "Add or replace one user-approved long-term memory in memory.md. Use a stable lowercase snake_case key for the subject; the same key automatically replaces its previous question and answer. Only call after the user explicitly asks FTW to remember something. The app must obtain explicit user approval before writing.",
            properties = linkedMapOf(
                "key" to stringProperty("Stable lowercase snake_case subject key, such as preferred_name or coffee_preference.", maxLength = MemoryDocument.MAX_KEY_LENGTH)
                    .put("pattern", "^[a-z0-9][a-z0-9_]{0,63}$"),
                "question" to stringProperty("A standalone question this memory answers.", maxLength = MemoryDocument.MAX_QUESTION_LENGTH),
                "answer" to stringProperty("The user's confirmed answer, written as a concise fact or preference.", maxLength = MemoryDocument.MAX_ANSWER_LENGTH),
            ),
            approvalPolicy = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
        ),
        spec(
            name = "forget_memory",
            description = "Delete one approved long-term memory by the key returned by recall_memories. Only call when the user explicitly asks FTW to forget it. The app must obtain explicit user approval before writing.",
            properties = linkedMapOf(
                "key" to stringProperty("Exact memory key to delete.", maxLength = MemoryDocument.MAX_KEY_LENGTH)
                    .put("pattern", "^[a-z0-9][a-z0-9_]{0,63}$"),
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
    )

    fun responsesApiDefinitions(): JSONArray = JSONArray().apply {
        specs.forEach { put(JSONObject(it.definition.toString())) }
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

    private fun booleanProperty(description: String): JSONObject = JSONObject()
        .put("type", "boolean")
        .put("description", description)

    private fun nullableNumberProperty(description: String): JSONObject = JSONObject()
        .put("type", JSONArray().put("number").put("null"))
        .put("description", description)
}
