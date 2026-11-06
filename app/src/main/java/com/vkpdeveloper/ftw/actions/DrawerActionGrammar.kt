package com.vkpdeveloper.ftw.actions

/**
 * Typed requests the drawer turns into app actions: "navigate to office",
 * "ride to airport", "text ana running late", "play lo-fi on spotify".
 * Plain words only, no model: what the user typed is what gets filled in.
 */
object DrawerActionGrammar {

    sealed interface Request {
        data class Navigate(val place: String) : Request
        data class Ride(val place: String) : Request
        data class Message(val name: String, val text: String, val channel: AppIntents.MessageChannel?) : Request
        data class Play(val query: String, val app: String?) : Request
        /** [text] still holds any time words; [place] is set for "when I leave work". */
        data class Remind(val text: String, val place: String?, val leaving: Boolean) : Request
    }

    fun parse(query: String): Request? {
        val q = query.trim().replace(Regex("\\s+"), " ")
        if (q.length < 4) return null
        REMIND_PLACE.matchEntire(q)?.let { m ->
            val leaving = m.groupValues[2].lowercase() == "leave"
            return Request.Remind(m.groupValues[1].trim(), m.groupValues[3].trim(), leaving)
        }
        REMIND.matchEntire(q)?.let { return Request.Remind(it.groupValues[1].trim(), null, false) }
        NAVIGATE.matchEntire(q)?.let { return Request.Navigate(it.groupValues[2].trim()) }
        RIDE.matchEntire(q)?.let { return Request.Ride(it.groupValues[2].trim()) }
        MESSAGE.matchEntire(q)?.let { m ->
            val verb = m.groupValues[1].lowercase()
            val channel = when (verb) {
                "whatsapp", "wa" -> AppIntents.MessageChannel.WHATSAPP
                "sms" -> AppIntents.MessageChannel.SMS
                else -> null
            }
            val name = m.groupValues[2].trim()
            val text = m.groupValues[3].trim().removePrefix("that ").trim()
            if (text.isEmpty()) return null
            return Request.Message(name, text, channel)
        }
        PLAY.matchEntire(q)?.let { m ->
            val what = m.groupValues[1].trim()
            val app = m.groupValues[2].trim().ifEmpty { null }
            if (what.isEmpty()) return null
            return Request.Play(what, app)
        }
        return null
    }

    private val REMIND_PLACE = Regex(
        "^remind me (?:to |about )?(.{2,200}?) when i (leave|get to|get|reach|arrive at|am at)\\s+(?:the |my )?([\\p{L} ]{2,30})$",
        RegexOption.IGNORE_CASE,
    )
    private val REMIND = Regex("^remind me (?:to |about )?(.{2,200})$", RegexOption.IGNORE_CASE)
    private val NAVIGATE = Regex("^(navigate to|directions to|take me to|drive to)\\s+(.{2,120})$", RegexOption.IGNORE_CASE)
    private val RIDE = Regex("^(ride to|cab to|taxi to|uber to|ola to|book a cab to|book a ride to)\\s+(.{2,120})$", RegexOption.IGNORE_CASE)

    /** The first word after the verb is the name; the rest is the message. */
    private val MESSAGE = Regex("^(text|message|msg|tell|whatsapp|wa|sms)\\s+([\\p{L}][\\p{L}.'-]{0,40})\\s+(.{1,500})$", RegexOption.IGNORE_CASE)
    private val PLAY = Regex("^play\\s+(.{2,120}?)(?:\\s+on\\s+([\\p{L}][\\p{L}\\p{N} ]{1,30}))?$", RegexOption.IGNORE_CASE)
}
