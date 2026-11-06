package com.vkpdeveloper.ftw.assistant

import org.json.JSONObject

/**
 * The most common commands in Hindi, in Devanagari and the Latin spelling people
 * type or speech services return: open, call, flashlight, timer and alarm. Hindi
 * puts the verb last ("WhatsApp खोलो", "मम्मी को कॉल करो"). Anything else goes to
 * the model, which understands Hindi already.
 */
internal object HindiCommands {
    private const val DO = "(?: (?:करो|करें|कर दो|करिए|दो|karo|karein|kar do|do))?"
    private val open = Regex("(.+?) (?:खोलो|खोलें|खोल दो|खोलिए|ओपन करो|ओपन करें|kholo|khol do|open karo)")
    private val call =
        Regex("(.+?) (?:को|ko) (?:कॉल|काल|फ़ोन|फोन|call|phone) (?:करो|करें|कर दो|लगाओ|लगा दो|karo|kar do|lagao|laga do)")
    private val torch =
        Regex("(?:टॉर्च|टोर्च|फ़्लैशलाइट|फ्लैशलाइट|torch|flashlight) (?:को )?(चालू|ऑन|जला|on|chalu|बंद|ऑफ|बुझा|off|band)$DO")
    private val timer =
        Regex(
            "(\\d{1,3}) (मिनट|सेकंड|घंटे|घंटा|minute|minutes|second|seconds|ghante|ghanta)(?: (?:का|की|ka|ki))? " +
                "(?:टाइमर|timer)(?: (?:लगाओ|लगा दो|सेट करो|शुरू करो|lagao|laga do|set karo|start karo))?"
        )
    private val alarm =
        Regex(
            "(?:(सुबह|दोपहर|शाम|रात|subah|dopahar|sham|shaam|raat) )?(\\d{1,2})(?:[:.](\\d{2}))? (?:बजे|baje)" +
                "(?: (?:का|ka))? (?:अलार्म|alarm)(?: (?:लगाओ|लगा दो|सेट करो|lagao|laga do|set karo))?"
        )

    /** Yes and no, as [VoiceMatcher.normalize] leaves them (it drops vowel signs). */
    val yes = setOf("हाँ", "हां", "हा", "जी हाँ", "हाँ जी", "ठीक है", "haan", "han", "haan ji", "theek hai").map(VoiceMatcher::normalize).toSet()
    val no = setOf("नहीं", "नही", "रहने दो", "मत करो", "nahi", "nahin", "rehne do").map(VoiceMatcher::normalize).toSet()

    fun parse(text: String): AssistantCommand? {
        val s =
            text.trim().trimEnd('।', '.', '!', '?').trim()
                .replace(Regex("[०-९]")) { ('0' + (it.value[0] - '०')).toString() }
                .replace(Regex("^(?:कृपया|please) | (?:प्लीज़|प्लीज|please)$"), "")
        call.matchEntire(s)?.let { return command("call_contact", "query" to it.groupValues[1]) }
        torch.matchEntire(s)?.let {
            val on = it.groupValues[1] in setOf("चालू", "ऑन", "जला", "on", "chalu")
            return command("set_flashlight", "enabled" to on)
        }
        timer.matchEntire(s)?.let {
            val n = it.groupValues[1].toInt()
            val unit = it.groupValues[2]
            val seconds =
                n * when {
                    unit.startsWith("घंट") || unit.startsWith("ghant") -> 3600
                    unit.startsWith("सेकंड") || unit.startsWith("second") -> 1
                    else -> 60
                }
            if (seconds in 1..86400) return command("start_timer", "seconds" to seconds, "label" to null)
        }
        alarm.matchEntire(s)?.let {
            val hour = it.groupValues[2].toInt()
            val minute = it.groupValues[3].ifBlank { "0" }.toInt()
            if (hour !in 1..12 || minute !in 0..59) return null
            val period =
                when (it.groupValues[1]) {
                    "सुबह", "subah" -> "am"
                    "दोपहर", "dopahar", "शाम", "sham", "shaam" -> "pm"
                    "रात", "raat" -> if (hour in 1..5 || hour == 12) "am" else "pm"
                    else -> "nearest"
                }
            return command("set_alarm", "hour" to hour, "minute" to minute, "period" to period, "label" to null)
        }
        // App names are matched against their Latin labels, so "व्हाट्सएप खोलो" goes to the model.
        open.matchEntire(s)?.let {
            val target = it.groupValues[1]
            if (target.length <= 80 && target.none { c -> c in '\u0900'..'\u097F' })
                return command("open_app", "query" to target, "profile" to null)
        }
        return null
    }

    private fun command(name: String, vararg fields: Pair<String, Any?>) =
        AssistantCommand(
            name,
            JSONObject().apply { fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } },
        )
}
