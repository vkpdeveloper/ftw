package com.vkpdeveloper.ftw.tasks

/**
 * Turns whatever the model actually emitted into task strings.
 *
 * The model is asked for a JSON array, but nothing enforces that, so both a
 * hand-rolled array reader and a newline fallback are kept. The array reader is
 * hand-rolled rather than `org.json` so this object stays pure JVM and can be
 * unit tested without an Android runtime.
 */
object TaskPlanParser {

    fun parse(raw: String, limit: Int): List<String> {
        if (limit <= 0 || raw.isBlank()) return emptyList()
        val entries = parseJsonArray(raw) ?: parseLines(raw)
        return normalize(entries, limit)
    }

    /**
     * Reads the outermost `[...]` in [raw], ignoring brackets that appear inside
     * quoted strings so prose or ```json fences around the array don't matter.
     * Returns null when there is no array to read, which hands [raw] to the
     * line-based fallback.
     */
    private fun parseJsonArray(raw: String): List<String>? {
        val start = raw.indexOf('[').takeIf { it >= 0 } ?: return null
        val items = mutableListOf<String>()
        var index = start + 1
        var depth = 1
        while (index < raw.length) {
            when (raw[index]) {
                '"' -> {
                    val quoted = readQuoted(raw, index) ?: return items.takeIf { it.isNotEmpty() }
                    if (depth == 1) items += quoted.first
                    index = quoted.second
                    continue
                }
                '[', '{' -> depth++
                ']', '}' -> {
                    depth--
                    if (depth == 0) return items
                }
            }
            index++
        }
        // Unterminated array (truncated output): keep the entries read so far.
        return items.takeIf { it.isNotEmpty() }
    }

    /** Reads the double-quoted string opening at [open]; returns it and the index just past the closing quote. */
    private fun readQuoted(raw: String, open: Int): Pair<String, Int>? {
        val builder = StringBuilder()
        var index = open + 1
        while (index < raw.length) {
            when (val char = raw[index]) {
                '\\' -> {
                    val escape = raw.getOrNull(index + 1) ?: return null
                    if (escape == 'u') {
                        val code = raw.substring(index + 2, (index + 6).coerceAtMost(raw.length))
                            .toIntOrNull(16) ?: return null
                        builder.append(code.toChar())
                        index += 6
                    } else {
                        builder.append(
                            when (escape) {
                                'n' -> '\n'
                                't' -> '\t'
                                'r' -> '\r'
                                'b' -> '\b'
                                else -> escape
                            },
                        )
                        index += 2
                    }
                }
                '"' -> return builder.toString() to index + 1
                else -> {
                    builder.append(char)
                    index++
                }
            }
        }
        return null
    }

    private fun parseLines(raw: String): List<String> = raw.lines()
        .map { line -> stripMarkers(line.trim()) }
        .filter { it.isNotEmpty() && !it.startsWith("```") }

    private fun stripMarkers(line: String): String {
        var text = line.removePrefix("- ").removePrefix("* ").removePrefix("• ").trim()
        text = ORDERED_MARKER.replace(text, "").trim()
        text = text.removeSurrounding("\"").removeSurrounding("'").trim()
        return text.removeSuffix(",").trim()
    }

    private fun normalize(entries: List<String>, limit: Int): List<String> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<String>()
        for (entry in entries) {
            val text = entry.trim()
                .take(TaskItem.MAX_TEXT_LENGTH)
                .trimEnd()
                .removeSuffix(".")
                .trim()
            if (text.isEmpty()) continue
            if (!seen.add(text.lowercase())) continue
            result += text
            if (result.size == limit) break
        }
        return result
    }

    private val ORDERED_MARKER = Regex("""^\d+[.)]\s+""")
}
