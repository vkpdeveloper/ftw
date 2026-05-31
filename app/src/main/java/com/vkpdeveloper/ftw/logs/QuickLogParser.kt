package com.vkpdeveloper.ftw.logs

/**
 * Parses the universal "log anything" grammar from the drawer query into a
 * typed [QuickLogEntry]. Mirrors the manual-money-log grammar shape.
 *
 *   weight 72.4              → body log
 *   mood 4 tired but ok      → mood log (numeric rating + optional note)
 *   water 250                → hydration
 *   read 30 atomic habits    → reading log (minutes + optional title)
 *   did 30 pushups           → workout log
 *   j <text> / journal <text>→ append to today's journal
 */
object QuickLogParser {

    private data class Verb(
        val kind: String,
        val aliases: List<String>,
        /** true → free-text payload (journal); false → "<number> [note]" payload. */
        val freeText: Boolean = false,
    )

    private val verbs = listOf(
        Verb("weight", listOf("weight", "wt")),
        Verb("mood", listOf("mood")),
        Verb("water", listOf("water", "hydrate")),
        Verb("reading", listOf("read", "reading")),
        Verb("workout", listOf("did", "workout")),
        Verb("journal", listOf("journal", "j"), freeText = true),
    )

    private val numberRegex = Regex("""^([\d,]+(?:\.\d+)?)(?:\s+(.+))?$""")

    fun parse(query: String): QuickLogEntry? {
        val trimmed = query.trim()
        val spaceIdx = trimmed.indexOf(' ')
        if (spaceIdx <= 0) return null
        val verbToken = trimmed.substring(0, spaceIdx).lowercase()
        val rest = trimmed.substring(spaceIdx + 1).trim()
        if (rest.isBlank()) return null

        val verb = verbs.firstOrNull { verbToken in it.aliases } ?: return null

        if (verb.freeText) {
            return QuickLogEntry(kind = verb.kind, value = null, note = rest, preview = rest)
        }

        val match = numberRegex.find(rest) ?: return null
        val value = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val note = match.groupValues.getOrNull(2)?.trim().orEmpty()
        val preview = buildString {
            append(verb.kind)
            append(' ')
            append(if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString())
            if (note.isNotBlank()) append(" · $note")
        }
        return QuickLogEntry(kind = verb.kind, value = value, note = note.ifBlank { null }, preview = preview)
    }
}

data class QuickLogEntry(
    val kind: String,
    val value: Double?,
    val note: String?,
    val preview: String,
)
