package com.vkpdeveloper.ftw.logs

/**
 * Parses the universal "log anything" grammar from the drawer query into a
 * typed [QuickLogEntry]. Mirrors the manual-money-log grammar shape.
 *
 *   weight 72.4              → body log
 *   mood 4 tired but ok      → mood log (numeric rating + optional note)
 *   water 250                → hydration
 *   read 30 atomic habits    → reading log (minutes + optional title)
 *   did 12 bench press       → workout set (reps + exercise, auto set number)
 *   did 12 bench press, 60kg → workout set with a detail after the comma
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
        Verb("journal", listOf("journal", "j"), freeText = true),
    )
    private val workoutAliases = listOf("did", "workout")

    private val numberRegex = Regex("""^([\d,]+(?:\.\d+)?)(?:\s+(.+))?$""")
    private val workoutRegex = Regex("""^(\d+)\s+(.+)$""")
    private val workoutPrefixRegex = Regex("""^(\d+)(?:\s+(.*))?$""")
    private val weightRegex = Regex("""\s+(\d+(?:\.\d+)?\s*(?:kgs?|lbs?|kg|lb))\s*$""", RegexOption.IGNORE_CASE)

    /** Top exercises across barbell, dumbbell, machine and bodyweight. */
    val EXERCISES = listOf(
        "Bench Press", "Incline Bench Press", "Decline Bench Press", "Overhead Press",
        "Barbell Squat", "Front Squat", "Deadlift", "Romanian Deadlift", "Sumo Deadlift",
        "Barbell Row", "Pendlay Row", "Barbell Curl", "Barbell Shrug", "Hip Thrust",
        "Dumbbell Bench Press", "Incline Dumbbell Press", "Dumbbell Shoulder Press",
        "Dumbbell Row", "Dumbbell Curl", "Hammer Curl", "Dumbbell Fly", "Lateral Raise",
        "Front Raise", "Rear Delt Fly", "Dumbbell Lunge", "Goblet Squat", "Dumbbell Shrug",
        "Concentration Curl", "Skullcrusher", "Dumbbell Pullover", "Arnold Press",
        "Lat Pulldown", "Seated Cable Row", "Cable Fly", "Triceps Pushdown",
        "Cable Curl", "Face Pull", "Leg Press", "Leg Extension", "Leg Curl",
        "Calf Raise", "Chest Press Machine", "Shoulder Press Machine", "Pec Deck",
        "Assisted Pull-up", "Hack Squat", "Smith Machine Squat", "Cable Crunch",
        "Pull-up", "Chin-up", "Push-up", "Dip", "Bodyweight Squat", "Lunge",
        "Plank", "Hanging Leg Raise", "Sit-up", "Burpee", "Mountain Climber",
        "Glute Bridge", "Russian Twist",
    )

    /**
     * If the query is a workout prefix like `did 12` or `did 12 inc`, returns
     * (reps, exercise suggestions) for the partial exercise text typed so far.
     */
    fun workoutSuggestions(query: String): Pair<Int, List<String>>? {
        val trimmed = query.trim()
        val spaceIdx = trimmed.indexOf(' ')
        if (spaceIdx <= 0) return null
        if (trimmed.substring(0, spaceIdx).lowercase() !in workoutAliases) return null
        val match = workoutPrefixRegex.find(trimmed.substring(spaceIdx + 1).trim()) ?: return null
        val reps = match.groupValues[1].toIntOrNull() ?: return null
        val partial = match.groupValues.getOrNull(2)?.trim().orEmpty()
        if (partial.contains(",")) return null
        if (EXERCISES.any { it.equals(partial, ignoreCase = true) }) return null
        val matches = if (partial.isBlank()) EXERCISES
        else EXERCISES.filter { it.contains(partial, ignoreCase = true) }
        return if (matches.isEmpty()) null else reps to matches.take(8)
    }

    fun parse(query: String): QuickLogEntry? {
        val trimmed = query.trim()
        val spaceIdx = trimmed.indexOf(' ')
        if (spaceIdx <= 0) return null
        val verbToken = trimmed.substring(0, spaceIdx).lowercase()
        val rest = trimmed.substring(spaceIdx + 1).trim()
        if (rest.isBlank()) return null

        if (verbToken in workoutAliases) return parseWorkout(rest)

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

    private fun parseWorkout(rest: String): QuickLogEntry? {
        val match = workoutRegex.find(rest) ?: return null
        val reps = match.groupValues[1].toIntOrNull() ?: return null
        val tail = match.groupValues[2].trim()
        val (rawExercise, commaDetail) = tail.split(",", limit = 2)
            .map { it.trim() }
            .let { it[0] to it.getOrNull(1)?.takeIf { d -> d.isNotBlank() } }

        // Pull a trailing weight token ("12kg", "12 kgs", "60 lbs") out of the
        // exercise name into the detail.
        val weightMatch = weightRegex.find(rawExercise)
        val exercise = (weightMatch?.let { rawExercise.removeRange(it.range) } ?: rawExercise).trim()
        val weight = weightMatch?.groupValues?.get(1)?.replace(" ", "")
        val detail = listOfNotNull(weight, commaDetail).joinToString(" · ").ifBlank { null }
        if (exercise.isBlank()) return null
        val preview = buildString {
            append("$reps $exercise")
            if (detail != null) append(" · $detail")
        }
        return QuickLogEntry(
            kind = "workout",
            value = reps.toDouble(),
            note = detail,
            preview = preview,
            exercise = exercise,
        )
    }
}

data class QuickLogEntry(
    val kind: String,
    val value: Double?,
    val note: String?,
    val preview: String,
    val exercise: String? = null,
)
