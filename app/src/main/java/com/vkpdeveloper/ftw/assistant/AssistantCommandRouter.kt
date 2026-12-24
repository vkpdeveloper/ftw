package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import org.json.JSONArray
import org.json.JSONObject

internal data class AssistantCommand(val name: String, val arguments: JSONObject)

/** Only complete, unambiguous action grammars qualify. Everything else goes to AI. */
internal object AssistantCommandRouter {
    /** [ringing] is whether an alarm or a timer is going off, so "stop" is about that. */
    fun parse(text: String, botName: String = "", ringing: Boolean = false): AssistantCommand? =
        readings(text, botName).firstNotNullOfOrNull { command(it, multiline = '\n' in text || '\r' in text, ringing) }

    private val STOP_RINGING =
        Regex(
            "(?:stop|cancel|dismiss)(?: (?:it|that|ringing))?|stop(?: stop)+|" +
                "(?:turn|switch|shut) (?:off|(?:it|that) off|off (?:it|that))|" +
                "(?:stop|turn off|switch off|shut off|cancel|dismiss|silence) (?:the |my )?(?:alarm|timer)|" +
                "(?:turn|switch|shut) (?:the |my )?(?:alarm|timer) off|" +
                "(?:(?:alarm|timer|ise|isko) )?bandh? (?:karo|kar do|kardo)|(?:(?:अलार्म|टाइमर|इसे) )?बंद (?:करो|कर दो)",
        )

    private val LEAD_IN =
        Regex(
            "^(?:(?:ok|okay|hey|hi|hello|yes|yeah|alright|so|well|um+|uh+|hmm+|now|just|please|kindly|actually|go ahead and|" +
                "can you|could you|would you|will you|i want to|i wanna|i need to|i(?:'d| would) like to|i (?:want|need) you to)" +
                "(?:[,.!]+\\s*|\\s+))+",
            RegexOption.IGNORE_CASE,
        )
    private val GREETING = Regex("(?:ok|okay|hey|hi|hello)\\W*$", RegexOption.IGNORE_CASE)
    private val POLITE_END = Regex("(?:[\\s,]+(?:please|thanks|thank you))+$", RegexOption.IGNORE_CASE)
    private val LOOSE_END = Regex("(?:[\\s,]+(?:please|thanks|thank you|for me|now|right now))+$")

    /**
     * What was asked without the words people start and end with: "okay Ponshi,
     * can you call mom please" is "call mom". A second reading drops a word that
     * only sounds like the bot's name, since speech rarely spells it right.
     */
    fun readings(text: String, botName: String = ""): List<String> {
        val whole = text.trim().trimEnd('.', '!', '?').trim().replace(Regex("\\s+"), " ")
        if (whole.length > 500) return emptyList()
        val lead = LEAD_IN.find(whole)?.value.orEmpty()
        val asked = whole.removePrefix(lead)
        val name = VoiceMatcher.normalize(botName)
        val called = asked.split(' ').take(name.split(' ').size).joinToString(" ")
        val named =
            name.isNotEmpty() && asked.length > called.length &&
                (VoiceMatcher.normalize(called) == name || GREETING.containsMatchIn(lead.trim()) && VoiceMatcher.score(called, name) > 50)
        return listOfNotNull(
            asked,
            if (named) asked.removePrefix(called).trimStart(' ', ',').let { it.removePrefix(LEAD_IN.find(it)?.value.orEmpty()) } else null,
        ).map { it.replace(POLITE_END, "") }.filter(String::isNotBlank)
    }

    /** People the phone can't look up by name: "call her", "call me later", "call a cab". */
    private val NOT_A_NAME =
        Regex(
            "(?:me|it|her|him|them|us|you|this|that|back|again|off|out|up|for|everyone|everybody|someone|somebody|anyone|" +
                "number|numbers|settings|history|log|logs|battery|storage|bill|screen|" +
                "an? (?:cab|taxi|car|ride|ambulance|doctor|plumber|electrician|mechanic|friend|meeting|lawyer))\\b.*|" +
                ".*\\b(?:call|open|dial|text|message|is|are|was|if|because|about|or|but|with|from|later|today|tonight)\\b.*"
        )

    /** Help on the way, whether or not it is a contact. */
    internal const val EMERGENCY = "ambulance|police|cops|fire (?:brigade|department|service|engine)|emergency(?: services?| number)?"

    /** "Mom at work" is still only a name and which of her numbers. */
    private val WHICH_NUMBER = Regex(" (?:at|on)(?: (?:his|her|their|the))? (?:mobile|cell|work|office|home)(?: phone| number)?$")

    private fun command(original: String, multiline: Boolean, ringing: Boolean): AssistantCommand? {
        val s = original.lowercase(java.util.Locale.ROOT).replace(LOOSE_END, "")
        if (s.isBlank()) return null
        if (ringing && STOP_RINGING.matches(s)) return command("turn_off_alarm")
        val task =
            Regex(
                    "(?:add (?:a )?task(?: to)?|add to (?:my )?tasks)[: ]+(.+)",
                    RegexOption.IGNORE_CASE,
                )
                .matchEntire(original)
        if (task != null) {
            if (multiline) return null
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
        Regex("(?:i )?(?:spent|paid) (?:rs\\.? ?|₹)?(\\d+(?:\\.\\d{1,2})?)(?: (?:rupees|rs|bucks|dollars))?(?: (?:on|for) (.+))?")
            .matchEntire(s.replace(Regex("(?<=\\d),(?=\\d)"), ""))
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
        // Ahead of the "after" rule below: "set an alarm after 45 mins" is an alarm, never a timer.
        Regex("(?:set|add|create) (?:an? )?alarm (?:in|after|for) (.+)").matchEntire(s)?.let { relative ->
            val minutes = durationSeconds(numbers(relative.groupValues[1]))?.let { it / 60 }
            if (minutes != null && minutes in 1..ClockRequest.MAX_ALARM_MINUTES)
                return command(
                    "set_alarm",
                    "hour" to null,
                    "minute" to null,
                    "period" to "nearest",
                    "in_minutes" to minutes.toInt(),
                    "label" to null,
                )
        }
        // Ahead of the comma rule below: "deep mode for 50 minutes, writing the report" is one command.
        deepModeStart(original)?.let { return it }
        // Ahead of the "not" rule below: "do not disturb on" is a request, not a refusal.
        phoneControl(s)?.let { return it }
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
                "pause playback",
                "stop music",
                "stop the music",
                "stop playing",
                "stop playback" -> "pause"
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
            var target =
                it.groupValues[1]
                    .replace(Regex("^(?:(?:maybe|up|the app|the|my) )+"), "")
                    .replace(Regex("(?<=\\S) app(?:lication)?$"), "")
            if (Regex("^(?:a|an|it|this|that|them|another|new)\\b|\\b(to|when|in|at|on|with|from|if|or)\\b").containsMatchIn(target)) return null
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
                    "brightness",
                    "brightness settings",
                    "display settings",
                    "screen settings" -> "display"
                    "sound settings",
                    "volume settings" -> "sound"
                    "battery settings",
                    "battery saver" -> "battery"
                    "location settings" -> "location"
                    "hotspot",
                    "hotspot settings" -> "hotspot"
                    "airplane mode",
                    "airplane mode settings",
                    "flight mode",
                    "flight mode settings" -> "airplane_mode"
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
        Regex("(?:call|phone|dial) (?:for )?(?:an? |the )?($EMERGENCY)").matchEntire(s)?.let {
            return command("call_contact", "query" to it.groupValues[1])
        }
        Regex("(?:call|phone|dial) (.+)").matchEntire(s)?.let {
            val target = it.groupValues[1]
            val name = target.replace(WHICH_NUMBER, "")
            if (Regex("\\b(to|when|in|at|on)\\b").containsMatchIn(name) || NOT_A_NAME.matches(name)) return null
            if (target.length <= 80 && name.split(' ').size <= 5) return command("call_contact", "query" to target)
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
        val alarm = Regex("(?:set|add|create) (?:an? )?alarm (?:at|for) (.+)").matchEntire(s)
        if (alarm != null) {
            val time = numbers(alarm.groupValues[1])
            if (time == "noon" || time == "midnight")
                return command(
                    "set_alarm",
                    "hour" to 12,
                    "minute" to 0,
                    "period" to if (time == "noon") "pm" else "am",
                    "label" to null,
                )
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
            return command(
                "set_alarm",
                "hour" to hour,
                "minute" to minute,
                "period" to period,
                "label" to null,
            )
        }
        val timer =
            Regex("(?:set|start) (?:an? )?timer (?:for )?(.+)").matchEntire(s)
                ?: Regex("(?:set|start) (?:an? )?(.+) timer").matchEntire(s)
        if (timer != null) {
            val total = durationSeconds(numbers(timer.groupValues[1]))
            if (total != null && total in 1..86400)
                return command("start_timer", "seconds" to total.toInt(), "label" to null)
        }
        return null
    }

    /** "1 hour 30 mins" in seconds, or null when it is not only a duration. */
    private fun durationSeconds(text: String): Long? {
        var rest = text.replace('-', ' ')
        var total = 0L
        val units = mutableSetOf<String>()
        while (rest.isNotBlank()) {
            val match =
                Regex("^(\\d+) (hours?|hrs?|minutes?|mins?|seconds?|secs?)(?: |$)").find(rest) ?: return null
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
        return total
    }

    /** Volume, Do Not Disturb, alarms, recent calls, and the switches Android keeps to its own settings pages. */
    private fun phoneControl(s: String): AssistantCommand? {
        fun said(phrases: String) = Regex(phrases).matches(s)
        fun volume(action: String, percent: Int? = null) = command("set_volume", "action" to action, "percent" to percent)
        val step = s.replace(Regex(" (?:a (?:bit|little)|some)(?: more)?$"), "")
        when {
            Regex("(?:turn )?(?:the )?volume up|turn up (?:the )?volume|turn it up|(?:make it )?louder|(?:increase|raise) (?:the )?volume").matches(step) ->
                return volume("up")
            Regex("(?:turn )?(?:the )?volume down|turn down (?:the )?volume|turn it down|(?:make it )?quieter|(?:lower|reduce|decrease) (?:the )?volume").matches(step) ->
                return volume("down")
            said("(?:full|max|maximum) volume|(?:(?:set|turn) )?(?:the )?volume (?:up )?(?:to )?(?:full|max|maximum)") -> return volume("set", 100)
            said("half volume|(?:(?:set|turn) )?(?:the )?volume (?:(?:up |down )?to )?half") -> return volume("set", 50)
            said("mute(?: the)?(?: sound| volume)?|(?:turn )?(?:the )?sound off|turn off (?:the )?sound") -> return volume("mute")
            said("unmute(?: the)?(?: sound| volume)?|(?:turn )?(?:the )?sound on|turn on (?:the )?sound") -> return volume("unmute")
            said("(?:do not disturb|dnd)(?: on)?|(?:turn on|switch on|enable) (?:do not disturb|dnd)|(?:turn|switch) (?:do not disturb|dnd) on") ->
                return command("set_do_not_disturb", "enabled" to true)
            said("(?:do not disturb|dnd) off|(?:turn off|switch off|disable) (?:do not disturb|dnd)|(?:turn|switch) (?:do not disturb|dnd) off") ->
                return command("set_do_not_disturb", "enabled" to false)
            said("open (?:do not disturb|dnd) settings") -> return command("open_settings", "page" to "do_not_disturb")
            said("(?:turn off|cancel|stop|delete) (?:my |the )?(?:next )?alarm|turn (?:my |the )?(?:next )?alarm off") -> return command("turn_off_alarm")
            said("(?:(?:show|open) )?(?:me )?my alarms|what alarms do i have(?: set)?") -> return command("show_clock", "page" to "alarms")
            said("(?:(?:show|open) )?(?:me )?my timers|(?:cancel|stop|pause) (?:the |my )?timer") -> return command("show_clock", "page" to "timers")
            said("redial|call back|call (?:the )?last number(?: again)?|(?:(?:show|open) )?(?:me )?(?:my |the )?(?:recent calls|missed calls|call history|call log)") ->
                return command("show_recent_calls")
            said("(?:(?:change|increase|raise|lower|reduce|decrease) (?:the )?)?brightness|(?:turn )?(?:the )?brightness (?:up|down)|turn (?:up|down) (?:the )?brightness") ->
                return command("open_settings", "page" to "display")
        }
        Regex("(?:set |turn |put )?(?:the )?volume (?:(?:up |down )?to |at )?(\\d{1,3})(?: ?%| percent)?")
            .matchEntire(numbers(s.replace(Regex("\\b(?:(?:a|one) )?hundred\\b"), "100")))
            ?.let { return it.groupValues[1].toInt().takeIf { percent -> percent <= 100 }?.let { percent -> volume("set", percent) } }
        val switch = "(wi-?fi|bluetooth|location|hotspot|airplane mode|flight mode|battery saver)"
        val page =
            (Regex("(?:(?:turn|switch) (?:on|off)|enable|disable) (?:the |my )?$switch").matchEntire(s)
                ?: Regex("(?:turn|switch) (?:the |my )?$switch (?:on|off)").matchEntire(s))
                ?.groupValues?.get(1) ?: return null
        return command(
            "open_settings",
            "page" to
                when (page) {
                    "wi-fi" -> "wifi"
                    "airplane mode", "flight mode" -> "airplane_mode"
                    "battery saver" -> "battery"
                    else -> page
                },
        )
    }

    private fun toggle(target: String, enabled: Boolean) =
        if (target in listOf("torch", "flashlight")) command("set_flashlight", "enabled" to enabled)
        else command("set_deep_mode", "active" to enabled, "goal" to null, "minutes" to null, "description" to null)

    /**
     * A start that names a length or what it is for: "deep mode for 50
     * minutes, writing the report", "start a 90 minute focus mode". A bare
     * "deep mode on" is left to [toggle].
     */
    private fun deepModeStart(original: String): AssistantCommand? {
        val match =
            Regex(
                    "(?:start |turn on |enable )?(?:a |an )?(?:(\\d+)[ -]min(?:ute)?s? )?(?:deep|focus) mode" +
                        "(?: for (\\d+) min(?:ute)?s?)?(?:[,:]? (?:for |on |to )?(.+))?",
                    RegexOption.IGNORE_CASE,
                )
                .matchEntire(original) ?: return null
        val minutes = match.groupValues[1].ifEmpty { match.groupValues[2] }.toIntOrNull()
        val goal = match.groupValues[3].trim()
        if (minutes == null && goal.isEmpty()) return null
        if (minutes != null && minutes !in 1..600) return null
        // "deep mode on", or a length said some other way ("for an hour"): not ours to guess.
        if (goal.lowercase(java.util.Locale.ROOT) in setOf("on", "off") ||
            Regex("\\b(hours?|minutes?|mins?|and|then|after|every|tomorrow|yesterday|not|never|without|instead|before|until)\\b|;", RegexOption.IGNORE_CASE).containsMatchIn(goal) ||
            goal.length > 120
        ) return null
        return command(
            "set_deep_mode",
            "active" to true,
            "goal" to goal.replaceFirstChar { it.uppercase() }.ifEmpty { null },
            "minutes" to minutes,
            "description" to null,
        )
    }

    private fun command(name: String, vararg fields: Pair<String, Any?>) =
        AssistantCommand(
            name,
            JSONObject().apply {
                fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
            },
        )

    /** "Twenty five" as "25". */
    fun numbers(text: String): String {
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
        listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").forEachIndexed { i, tens ->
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
