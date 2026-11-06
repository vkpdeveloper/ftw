package com.vkpdeveloper.ftw.assistant

import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject

internal data class AssistantCommand(val name: String, val arguments: JSONObject)

/** Only complete, unambiguous action grammars qualify. Everything else goes to AI. */
internal object AssistantCommandRouter {
    fun parse(text: String, now: Calendar = Calendar.getInstance()): AssistantCommand? {
        val original =
            text
                .trim()
                .trimEnd('.', '!', '?')
                .trim()
                .replace(Regex("\\s+"), " ")
                .replace(Regex("^please | please$", RegexOption.IGNORE_CASE), "")
        val s =
            original
                .lowercase(java.util.Locale.ROOT)
                .replace(Regex("\\s+"), " ")
                .removePrefix("please ")
                .removeSuffix(" please")
        if (s.isBlank() || s.length > 500) return null
        val task =
            Regex(
                    "(?:add (?:a )?task(?: to)?|add to (?:my )?tasks)[: ]+(.+)",
                    RegexOption.IGNORE_CASE,
                )
                .matchEntire(original)
        if (task != null) {
            if ('\n' in text || '\r' in text) return null
            val tail = task.groupValues[1]
            if (
                Regex(
                        "[,;\\n]|\\b(and|then|tomorrow|today|next|every|on|at|by)\\b",
                        RegexOption.IGNORE_CASE,
                    )
                    .containsMatchIn(tail) || tail.split(' ').size > 20
            )
                return null
            // Retain spelling and capitalization of the task body.
            return command(
                "add_tasks",
                "tasks" to JSONArray().put(tail),
                "date" to null,
            )
        }
        // "focus on my thesis till 5", "deep mode for 25 minutes": a timed block
        // is unambiguous. Untimed ones with a task go to AI to pick the apps.
        com.vkpdeveloper.ftw.wellbeing.FocusSentence.parse(original)?.let { focus ->
            val endsAt = focus.endsAt ?: return@let
            val minutes = ((endsAt - System.currentTimeMillis() + 59_999) / 60_000).toInt()
            return command(
                "set_deep_mode",
                "active" to true,
                "description" to focus.task,
                "minutes" to minutes,
                "allowed_apps" to JSONArray(),
            )
        }
        alarm(s, now)?.let { return it }
        HindiCommands.parse(s)?.let { return it }
        Regex("(?:i )?(?:spent|paid) (?:rs\\.? ?|₹)?(\\d+(?:\\.\\d{1,2})?)(?: (?:rupees|rs|bucks|dollars))?(?: (?:on|for) (.+))?")
            .matchEntire(s.replace(Regex("(?<=\\d),(?=\\d{3})"), ""))
            ?.let {
                val note = it.groupValues[2]
                if (Regex("\\b(and|yesterday|last|ago)\\b").containsMatchIn(note) || note.length > 80) return null
                return command("log_spend", "amount" to it.groupValues[1].toDouble(), "note" to note.ifBlank { null })
            }
        Regex("(?:i'?m |i am )?(?:done with|finished|i finished) (?:the )?(?:task )?(.+)").matchEntire(s)?.let {
            val query = it.groupValues[1]
            if (Regex("\\b(habit|and|then|yesterday|tomorrow)\\b").containsMatchIn(query) || query.length > 80) return null
            return command("finish_task", "query" to query)
        }
        // Exact phrases, checked before the word filter below ("do not disturb" has "not").
        quickSetting(s)?.let { return command("quick_setting", "action" to it) }
        if (
            Regex(
                    "\\b(and|then|after|every|tomorrow|yesterday|not|never|without|instead|before|until)\\b|[,;]"
                )
                .containsMatchIn(s)
        )
            return null
        val media =
            when (s) {
                "next song",
                "next track",
                "play next song",
                "play the next song",
                "skip song",
                "skip this song",
                "skip track",
                "skip to next song" -> "next"
                "previous song",
                "previous track",
                "play previous song",
                "play the previous song",
                "go back a song" -> "previous"
                "pause",
                "pause song",
                "pause the song",
                "pause music",
                "pause the music",
                "pause playback" -> "pause"
                "play",
                "play music",
                "play song",
                "resume",
                "resume music",
                "resume playback",
                "resume song" -> "play"
                else -> null
            }
        if (media != null) return command("control_media", "action" to media)
        teaching.matchEntire(s)?.let {
            val name = it.groupValues[2]
            if (name.length <= 80) return command("name_contact", "relation" to it.groupValues[1], "name" to name)
        }
        Regex("(?:turn |switch )?(on|off) (?:the )?(flashlight|torch|deep mode|focus mode)")
            .matchEntire(s)
            ?.let {
                return toggle(it.groupValues[2], it.groupValues[1] == "on")
            }
        Regex("(?:turn |switch )?(?:the )?(flashlight|torch|deep mode|focus mode) (on|off)")
            .matchEntire(s)
            ?.let {
                return toggle(it.groupValues[1], it.groupValues[2] == "on")
            }
        Regex("(enable|disable|start|stop) (?:the )?(deep mode|focus mode|flashlight|torch)")
            .matchEntire(s)
            ?.let {
                return toggle(it.groupValues[2], it.groupValues[1] in listOf("enable", "start"))
            }
        Regex("(?:open|launch) (.+)").matchEntire(s)?.let {
            var target = it.groupValues[1].removePrefix("maybe ").removePrefix("the app ")
            if (Regex("\\b(to|when|in|at|on)\\b").containsMatchIn(target)) return null
            val page =
                when (target) {
                    "usb debugging",
                    "developer options",
                    "developer settings" -> "developer"
                    "settings",
                    "phone settings" -> "general"
                    "wifi settings",
                    "wi-fi settings",
                    "wifi",
                    "wi-fi" -> "wifi"
                    "bluetooth settings",
                    "bluetooth" -> "bluetooth"
                    "notification access" -> "notification_access"
                    else -> null
                }
            if (page != null) return command("open_settings", "page" to page)
            var profile: String? = null
            for (p in listOf("work", "personal")) {
                if (target.startsWith("$p ")) {
                    profile = p
                    target = target.removePrefix("$p ")
                }
            }
            if (target.isNotBlank() && target.length <= 80)
                return command("open_app", "query" to target, "profile" to profile)
        }
        Regex("(?:call|phone|dial) (.+)").matchEntire(s)?.let {
            val target = it.groupValues[1]
            if (Regex("\\b(to|when|in|at|on)\\b").containsMatchIn(target)) return null
            if (target.length <= 80) return command("call_contact", "query" to target)
        }
        Regex("unmark (?:habit )?(.+)").matchEntire(s)?.let {
            val query = it.groupValues[1]
            if (Regex("\\b(on|for|today|next|last)\\b").containsMatchIn(query)) return null
            return command("set_habit_done", "query" to query, "done" to false)
        }
        Regex("(?:mark|complete) (?:habit )?(.+?) (?:as )?done").matchEntire(s)?.let {
            val query = it.groupValues[1]
            if (Regex("\\b(on|for|today|next|last)\\b").containsMatchIn(query)) return null
            return command("set_habit_done", "query" to query, "done" to true)
        }
        Regex("(?:complete habit|mark habit) (.+)").matchEntire(s)?.let {
            val query = it.groupValues[1]
            if (Regex("\\b(on|for|today|next|last)\\b").containsMatchIn(query)) return null
            return command("set_habit_done", "query" to query, "done" to true)
        }
        val timer =
            Regex("(?:set|start) (?:an? )?timer (?:for )?(.+)").matchEntire(s)
                ?: Regex("(?:set|start) (?:an? )?(.+) timer").matchEntire(s)
        if (timer != null) {
            var rest = numbers(timer.groupValues[1]).replace('-', ' ')
            var total = 0L
            val units = mutableSetOf<String>()
            while (rest.isNotBlank()) {
                val match =
                    Regex("^(\\d+) (hours?|hrs?|minutes?|mins?|seconds?|secs?)(?: |$)").find(rest)
                        ?: return null
                val unit = match.groupValues[2].take(1)
                if (!units.add(unit)) return null
                val n = match.groupValues[1].toLongOrNull()?.takeIf { it <= 86400 } ?: return null
                total +=
                    n *
                        when (unit) {
                            "h" -> 3600
                            "m" -> 60
                            else -> 1
                        }
                rest = rest.substring(match.value.length)
            }
            if (total in 1..86400)
                return command("start_timer", "seconds" to total.toInt(), "label" to null)
        }
        return null
    }

    /**
     * "alarm at 7", "alarm 6 am tomorrow", "alarm 7 every weekday", "alarm in 20 minutes".
     * Clock alarms are a time of day, so "tomorrow" only checks that the time has passed today.
     */
    private fun alarm(s: String, now: Calendar): AssistantCommand? {
        val spoken =
            Regex("(?:(?:set|add|create) (?:an? )?|an? )?alarm (?:at |for )?(.+)").matchEntire(s) ?: return null
        var time = numbers(spoken.groupValues[1])
        Regex("in (\\d{1,3}) (minutes?|mins?|hours?|hrs?)").matchEntire(time)?.let {
            val amount = it.groupValues[1].toInt()
            if (amount == 0) return null
            val at = (now.clone() as Calendar).apply {
                add(if (it.groupValues[2].startsWith("h")) Calendar.HOUR_OF_DAY else Calendar.MINUTE, amount)
            }
            if (at.timeInMillis - now.timeInMillis > 24 * 3600_000L) return null
            return command(
                "set_alarm",
                "hour" to at.get(Calendar.HOUR_OF_DAY),
                "minute" to at.get(Calendar.MINUTE),
                "period" to "24_hour",
                "label" to null,
            )
        }
        var days: List<Int>? = null
        var tomorrow = false
        Regex(" (?:every weekday|on weekdays|weekdays)$").find(time)?.let {
            days = (Calendar.MONDAY..Calendar.FRIDAY).toList()
            time = time.removeRange(it.range)
        }
        Regex(" (?:every day|daily)$").find(time)?.let {
            days = (Calendar.SUNDAY..Calendar.SATURDAY).toList()
            time = time.removeRange(it.range)
        }
        Regex(" tomorrow(?: morning)?$").find(time)?.let {
            tomorrow = true
            time = time.removeRange(it.range)
        }
        Regex("^tomorrow (?:at )?").find(time)?.let {
            tomorrow = true
            time = time.removeRange(it.range)
        }
        val (hour, minute, period) = alarmTime(time) ?: return null
        // A bare hour tomorrow is a morning: "alarm 6 tomorrow" is 6 AM.
        val finalPeriod = if (tomorrow && period == "nearest") "am" else period
        if (tomorrow) {
            val resolved =
                when (finalPeriod) {
                    "am" -> hour % 12
                    "pm" -> hour % 12 + 12
                    else -> hour
                }
            val later = resolved * 60 + minute > now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            // That time is still ahead today, so a Clock alarm would ring today, not tomorrow.
            if (later) return null
        }
        return command(
            "set_alarm",
            "hour" to hour,
            "minute" to minute,
            "period" to finalPeriod,
            "label" to null,
            *days?.let { arrayOf("days" to JSONArray(it)) }.orEmpty(),
        )
    }

    private fun alarmTime(time: String): Triple<Int, Int, String>? {
        if (time == "noon" || time == "midnight") return Triple(12, 0, if (time == "noon") "pm" else "am")
        val m =
            Regex(
                    "(\\d{1,2})(?::(\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.|(?:in the |this |at )?(?:morning|afternoon|evening|night))?"
                )
                .matchEntire(time) ?: return null
        val hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].ifBlank { "0" }.toInt()
        if (hour !in 0..23 || minute !in 0..59) return null
        val clue = m.groupValues[3]
        val period =
            when {
                clue.isBlank() -> if (hour == 0 || hour > 12) "24_hour" else "nearest"
                hour !in 1..12 -> return null
                clue in listOf("am", "a.m.") || clue.endsWith("morning") -> "am"
                clue.endsWith("night") -> if (hour in 1..5 || hour == 12) "am" else "pm"
                else -> "pm"
            }
        return Triple(hour, minute, period)
    }

    /** "My mom is Priya": only words Contacts knows as relations, so "the sky is blue" is not one. */
    private val teaching =
        Regex(
            "(?:remember (?:that )?)?(?:my )?(" +
                ContactNames.teachable.sortedByDescending { it.length }.joinToString("|") +
                ") is (?:called |named )?(.+)"
        )

    /** Volume, Do Not Disturb, and the Wi-Fi and Bluetooth panels. */
    private fun quickSetting(s: String): String? {
        val volume =
            when (s) {
                "volume up", "turn up the volume", "turn the volume up", "increase the volume",
                "increase volume", "raise the volume", "louder" -> "volume_up"
                "volume down", "turn down the volume", "turn the volume down", "decrease the volume",
                "decrease volume", "lower the volume", "quieter" -> "volume_down"
                "mute", "mute the music", "mute music", "mute media", "mute the sound" -> "mute"
                "unmute", "unmute the music", "unmute music", "unmute media" -> "unmute"
                else -> null
            }
        if (volume != null) return volume
        val switch =
            Regex("(?:turn |switch )?(on|off) (?:the )?(do not disturb|dnd|wi-?fi|bluetooth)").matchEntire(s)?.let {
                it.groupValues[2] to it.groupValues[1]
            }
                ?: Regex("(?:turn |switch )?(?:the )?(do not disturb|dnd|wi-?fi|bluetooth) (on|off)").matchEntire(s)?.let {
                    it.groupValues[1] to it.groupValues[2]
                }
                ?: return null
        val (target, state) = switch
        return when (target) {
            "do not disturb", "dnd" -> "dnd_$state"
            "bluetooth" -> "bluetooth"
            else -> "wifi"
        }
    }

    private fun toggle(target: String, enabled: Boolean) =
        if (target in listOf("torch", "flashlight")) command("set_flashlight", "enabled" to enabled)
        else command("set_deep_mode", "active" to enabled, "description" to null)

    private fun command(name: String, vararg fields: Pair<String, Any?>) =
        AssistantCommand(
            name,
            JSONObject().apply {
                fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
            },
        )

    private fun numbers(text: String): String {
        val words =
            listOf(
                "zero",
                "one",
                "two",
                "three",
                "four",
                "five",
                "six",
                "seven",
                "eight",
                "nine",
                "ten",
                "eleven",
                "twelve",
                "thirteen",
                "fourteen",
                "fifteen",
                "sixteen",
                "seventeen",
                "eighteen",
                "nineteen",
            )
        var value = text
        listOf("twenty", "thirty", "forty", "fifty").forEachIndexed { i, tens ->
            for (n in 9 downTo 1) value =
                value.replace(Regex("\\b$tens[ -]${words[n]}\\b"), ((i + 2) * 10 + n).toString())
            value = value.replace(Regex("\\b$tens\\b"), ((i + 2) * 10).toString())
        }
        words.forEachIndexed { i, word ->
            value = value.replace(Regex("\\b$word\\b"), i.toString())
        }
        return value
    }
}
