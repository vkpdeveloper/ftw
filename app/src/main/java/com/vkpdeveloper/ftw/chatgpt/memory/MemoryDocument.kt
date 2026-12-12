package com.vkpdeveloper.ftw.chatgpt.memory

data class MemoryEntry(
    val key: String,
    val question: String,
    val answer: String,
    val updatedAt: Long,
)

enum class MemoryEvent {
    ADDED,
    UPDATED,
}

data class MemoryMutation(
    val event: MemoryEvent,
    val entry: MemoryEntry,
    val entries: List<MemoryEntry>,
)

/** Pure parser and index for the user-owned `memory.md` document. */
object MemoryDocument {
    const val MAX_ENTRIES = 100
    const val MAX_KEY_LENGTH = 64
    const val MAX_QUESTION_LENGTH = 240
    const val MAX_ANSWER_LENGTH = 1_000
    const val MAX_PROMPT_CHARS = 24_000

    private val keyPattern = Regex("^[a-z0-9][a-z0-9_]{0,63}$")
    private val whitespace = Regex("\\s+")
    private val tokenPattern = Regex("[\\p{L}\\p{N}]+")
    private val stopWords = setOf(
        "a", "an", "and", "are", "as", "at", "be", "by", "did", "do", "does", "for", "from",
        "how", "i", "in", "is", "it", "me", "my", "of", "on", "or", "that", "the", "this",
        "to", "user", "was", "what", "when", "where", "which", "who", "why", "with", "you", "your",
    )

    fun isValidKey(key: String): Boolean = keyPattern.matches(key)

    fun cleanText(value: String, maxLength: Int): String = value
        .replace(whitespace, " ")
        .trim()
        .take(maxLength)

    fun parse(markdown: String): List<MemoryEntry> {
        val entries = LinkedHashMap<String, MemoryEntry>()
        var key: String? = null
        var question: String? = null
        var answer: String? = null
        var updatedAt = 0L

        fun flush() {
            val currentKey = key ?: return
            val currentQuestion = question?.takeIf(String::isNotBlank) ?: return
            val currentAnswer = answer?.takeIf(String::isNotBlank) ?: return
            val candidate = MemoryEntry(currentKey, currentQuestion, currentAnswer, updatedAt)
            val previous = entries[currentKey]
            if (previous == null || candidate.updatedAt >= previous.updatedAt) entries[currentKey] = candidate
        }

        markdown.lineSequence().forEach { rawLine ->
            val line = rawLine.trimEnd()
            if (line.startsWith("## ")) {
                flush()
                key = line.removePrefix("## ").trim().takeIf(::isValidKey)
                question = null
                answer = null
                updatedAt = 0L
            } else if (key != null && line.startsWith(QUESTION_PREFIX)) {
                question = cleanText(line.removePrefix(QUESTION_PREFIX), MAX_QUESTION_LENGTH)
            } else if (key != null && line.startsWith(ANSWER_PREFIX)) {
                answer = cleanText(line.removePrefix(ANSWER_PREFIX), MAX_ANSWER_LENGTH)
            } else if (key != null && line.startsWith(UPDATED_PREFIX)) {
                updatedAt = line.removePrefix(UPDATED_PREFIX).removeSuffix(UPDATED_SUFFIX)
                    .trim().toLongOrNull()?.coerceAtLeast(0) ?: 0L
            }
        }
        flush()
        return entries.values.sortedWith(compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { it.key })
    }

    fun render(entries: List<MemoryEntry>): String = buildString {
        appendLine("# CalmOS Memory")
        appendLine()
        appendLine("User-provided facts and preferences shared by CalmOS chat and the voice assistant.")
        appendLine("Each subject key is unique. Updating the same key replaces its previous answer.")
        entries
            .groupBy(MemoryEntry::key)
            .values
            .map { versions -> versions.maxBy(MemoryEntry::updatedAt) }
            .sortedWith(compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { it.key })
            .forEach { entry ->
                appendLine()
                appendLine("## ${entry.key}")
                appendLine()
                appendLine("$QUESTION_PREFIX ${cleanText(entry.question, MAX_QUESTION_LENGTH)}")
                appendLine("$ANSWER_PREFIX ${cleanText(entry.answer, MAX_ANSWER_LENGTH)}")
                appendLine("$UPDATED_PREFIX${entry.updatedAt.coerceAtLeast(0)}$UPDATED_SUFFIX")
            }
    }

    fun upsert(
        entries: List<MemoryEntry>,
        key: String,
        question: String,
        answer: String,
        nowEpochMs: Long,
    ): MemoryMutation {
        require(isValidKey(key)) { "Memory key must be lowercase snake_case." }
        val cleanQuestion = cleanText(question, MAX_QUESTION_LENGTH)
        val cleanAnswer = cleanText(answer, MAX_ANSWER_LENGTH)
        require(cleanQuestion.isNotBlank()) { "Memory question cannot be blank." }
        require(cleanAnswer.isNotBlank()) { "Memory answer cannot be blank." }

        val existing = entries.firstOrNull { it.key == key }
        require(existing != null || entries.size < MAX_ENTRIES) { "Memory limit reached." }
        val next = MemoryEntry(key, cleanQuestion, cleanAnswer, nowEpochMs.coerceAtLeast(0))
        val updated = entries.filterNot { it.key == key } + next
        return MemoryMutation(
            event = if (existing == null) MemoryEvent.ADDED else MemoryEvent.UPDATED,
            entry = next,
            entries = updated.sortedWith(compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { it.key }),
        )
    }

    fun forget(entries: List<MemoryEntry>, key: String): List<MemoryEntry>? {
        if (entries.none { it.key == key }) return null
        return entries.filterNot { it.key == key }
    }

    fun search(entries: List<MemoryEntry>, query: String?, limit: Int): List<MemoryEntry> {
        val boundedLimit = limit.coerceIn(1, 20)
        val needle = cleanText(query.orEmpty(), MAX_QUESTION_LENGTH).lowercase()
        if (needle.isBlank()) return entries.sortedByDescending { it.updatedAt }.take(boundedLimit)
        val queryTokens = tokens(needle)
        return entries.mapNotNull { entry ->
            val keyText = entry.key.replace('_', ' ')
            val question = entry.question.lowercase()
            val answer = entry.answer.lowercase()
            val keyTokens = tokens(keyText)
            val questionTokens = tokens(question)
            val answerTokens = tokens(answer)
            val score =
                queryTokens.count { it in keyTokens } * 6 +
                    queryTokens.count { it in questionTokens } * 3 +
                    queryTokens.count { it in answerTokens } +
                    (if (keyText.contains(needle)) 8 else 0) +
                    (if (question.contains(needle)) 5 else 0) +
                    (if (answer.contains(needle)) 2 else 0)
            entry.takeIf { score > 0 }?.let { ScoredMemory(it, score) }
        }.sortedWith(compareByDescending<ScoredMemory> { it.score }.thenByDescending { it.entry.updatedAt })
            .take(boundedLimit)
            .map(ScoredMemory::entry)
    }

    fun promptContext(entries: List<MemoryEntry>): String {
        val out = StringBuilder()
        for (entry in entries.sortedWith(compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { it.key })) {
            val line = "- key=${entry.key} | Q: ${promptSafe(entry.question)} | A: ${promptSafe(entry.answer)}\n"
            if (out.length + line.length > MAX_PROMPT_CHARS) break
            out.append(line)
        }
        return out.toString().trimEnd()
    }

    private fun tokens(value: String): Set<String> = tokenPattern.findAll(value.lowercase())
        .map(MatchResult::value)
        .filter { it.length > 1 && it !in stopWords }
        .toSet()

    private fun promptSafe(value: String): String = value
        .replace('<', '‹')
        .replace('>', '›')
        .replace('|', '¦')

    private data class ScoredMemory(val entry: MemoryEntry, val score: Int)

    private const val QUESTION_PREFIX = "**Question:**"
    private const val ANSWER_PREFIX = "**Answer:**"
    private const val UPDATED_PREFIX = "<!-- updated_at: "
    private const val UPDATED_SUFFIX = " -->"
}
