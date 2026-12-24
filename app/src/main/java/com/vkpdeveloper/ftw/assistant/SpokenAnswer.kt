package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.actions.AppOption
import com.vkpdeveloper.ftw.actions.AppPick
import com.vkpdeveloper.ftw.actions.AppPicker

/** What the assistant just asked. One choice is a yes or no question, several are a "which one?". */
internal class AskedQuestion(
    val text: String,
    val choices: List<AssistantChoice>,
    val spoken: String = text,
    /** The tool waiting for the answer, so "call her" can answer a call question. */
    val tool: String? = null,
    val botName: String = "",
    /** What the user called the one being asked about, when it is saved under another word: "mom" for "Maa". */
    val alias: String = "",
)

/**
 * What a reply to the assistant's own question means.
 *
 * A wrong yes places a phone call, so [Yes] is a closed grammar: every word has
 * to be a yes, a filler, or something the question itself said. One word it
 * doesn't know makes the reply [Unclear], which asks again and never acts.
 */
internal sealed interface SpokenAnswer {
    data object Yes : SpokenAnswer

    data object No : SpokenAnswer

    /** [sure] is false for a name that is only close: "Rahul Mehra" when "Rahul Mehta" was offered. */
    data class Pick(val choice: AssistantChoice, val sure: Boolean = true) : SpokenAnswer

    /** "Wait": nothing happens and the question stays open. */
    data object Wait : SpokenAnswer

    /** "Sorry, who?": the question is said once more. */
    data object Again : SpokenAnswer

    /**
     * A new [request] instead of an answer: "no, call Dad instead".
     * [corrects] is true after "no" or "I meant", where a bare name replaces
     * the one in the question.
     */
    data class Instead(val request: String, val corrects: Boolean) : SpokenAnswer

    data object Unclear : SpokenAnswer

    companion object {
        fun read(text: String, question: AskedQuestion): SpokenAnswer {
            val said = words(text)
            if (said.isEmpty()) return Unclear
            val several = question.choices.size > 1
            if (several) question.choices.singleOrNull { words(it.label) == said }?.let { return Pick(it) }
            val echo = echoOf(question)
            val verbs = verbs(question.tool)
            when {
                // The alarm is what gets cancelled, not the question.
                question.tool == "turn_off_alarm" && endsAlarm(said) -> return if (text.trim().endsWith("?")) Unclear else Yes
                isWait(said) -> return Wait
                only(said, "$AGAIN|$FILLER|$HOLD|$WEAK_YES", AGAIN) -> return Again
                isNo(said, verbs, echo) -> return No
                // "Yes?" is a question back, not a go-ahead.
                isYes(said, question.tool, echo) -> return if (text.trim().endsWith("?") || isHeardBack(said, question)) Unclear else Yes
            }
            if (several) {
                val pick = pick(said, question)
                if (pick?.sure != true) otherPerson(said, question)?.let { return Instead("call $it", corrects = false) }
                // "No, mobile" can be a pick or "not mobile": ask. "No, the second one" can't.
                if (pick != null) return if (REFUSED.containsMatchIn(said) && !isOrdinal(said)) Unclear else pick
            } else if (namesOnlyChoice(said, question)) return Yes
            return instead(text, said, question, echo) ?: if (CALLED_OFF.containsMatchIn(said)) No else Unclear
        }

        /** "Yes bank" after "call Yes Bank?", or "Han" after "call Han?": the phone may be hearing itself. */
        private fun isHeardBack(said: String, question: AskedQuestion): Boolean {
            val asked = " ${words(question.spoken)} "
            return asked.endsWith(" $said ") || ' ' in said && " $said " in asked
        }

        /** A bare yes, with no question to compare it to. "Save this" is a request then. */
        fun isYes(text: String) = isYes(words(text), null, emptyList(), verbs = "-")

        /** A bare no or cancel, with no question to compare it to. */
        fun isNo(text: String) = isNo(words(text), "do", emptyList())

        /** Calls the whole thing off, unlike a "no" that may answer the question. */
        fun isDismissal(text: String) = only(words(text), "$CALL_OFF|$FILLER|$WEAK_YES|no|nope|nah", CALL_OFF)

        /** Lower case, no punctuation, and "don't" as one word. */
        private fun words(text: String) = VoiceMatcher.normalize(text.replace(Regex("['’‘`]"), ""))

        private fun phrases(vararg all: String) = all.joinToString("|", transform = ::words)

        private val STRONG_YES = phrases(
            "yes", "yess", "yeah", "yea", "yeh", "yep", "yeap", "yup", "yah", "ya", "sure", "sure thing",
            "of course", "absolutely", "definitely", "certainly", "correct", "confirm", "confirmed", "go ahead",
            "go for it", "do it", "do that", "please do", "proceed", "sounds good", "that's right", "that's the one",
            "haan", "han", "haa", "ha ji", "bilkul", "kar do", "kardo", "karo", "kar dijiye",
            "हाँ", "हां", "हा जी", "बिल्कुल", "कर दो", "करो",
        )
        /** Also how people start any sentence, so "okay cancel" is still a no. */
        private val WEAK_YES = phrases("ok", "okay", "okey", "alright", "all right", "theek hai", "thik hai", "ठीक है")

        private val CALL_OFF = phrases(
            "cancel", "cancel it", "cancel that", "cancel this", "stop", "stop it", "leave it", "leave that",
            "forget it", "forget that", "forget about it", "never mind", "nevermind", "skip it", "drop it", "abort", "call it off",
            "no thanks", "no thank you", "nothing", "rehne do", "rahne do", "chhodo", "chodo", "रहने दो", "छोड़ो",
        )
        private val NO = CALL_OFF + "|" + phrases(
            "no", "nope", "nah", "naah", "naa", "na", "naw", "no way", "no need", "don't", "do not", "don't do it",
            "don't do that", "not now", "not today", "not yet", "not her", "not him", "not them", "not that",
            "not this", "not that one", "not this one", "later", "another time", "wrong", "wrong one",
            "wrong person", "wrong number", "none", "none of these", "none of them", "none of those", "neither",
            "neither of them", "nobody", "no one", "nahi", "nahin", "nai", "mat", "mat karo", "mat karna",
            "koi nahi", "nahi karna", "nahin karna", "abhi nahi", "abhi nahin", "baad mein", "baad me",
            "नहीं", "नही", "ना", "मत", "मत करो", "मत करना", "नहीं करना", "अभी नहीं", "बाद में",
        )
        /** What people add around a no. "It's okay" alone could be either, so it is never a yes. */
        private val AROUND_NO = phrases(
            "it's okay", "it's ok", "that's okay", "that's ok", "it's fine", "that's fine", "it's alright", "i'm good",
            "i am good", "i'm fine", "all good", "so much", "i", "i don't want to", "i don't want that", "i don't want it",
            "i do not want to", "want to", "want", "to", "you", "it", "that", "bother", "worry", "anymore",
        )
        private val HOLD = phrases(
            "wait", "hold on", "hang on", "hold it", "pause", "one second", "one sec", "one minute", "one moment",
            "1 second", "1 sec", "1 minute", "a second", "a sec", "a minute", "a moment", "in a second", "in a minute",
            "give me a second", "give me a sec", "give me a minute", "give me a moment", "let me think", "let me see",
            "ruko", "ruk jao", "ek minute", "ek second", "रुको", "एक मिनट",
        )
        private val AGAIN = phrases(
            "what", "what was that", "what did you say", "huh", "sorry", "pardon", "pardon me", "excuse me",
            "come again", "say that again", "say it again", "say again", "repeat", "repeat that", "again", "who",
            "call who", "which", "which one", "which ones", "what are they", "what are the options",
            "what are my options", "really", "are you sure", "you sure", "kya", "kaun", "क्या",
        )
        private val FILLER = phrases(
            "um", "umm", "uh", "uhh", "hmm", "mm", "oh", "ah", "well", "so", "please", "thanks", "thank you", "now",
            "right now", "just", "then", "and", "hey", "sorry", "great", "perfect", "cool", "ji", "bro",
            "bhai", "yaar", "man", "dude", "buddy", "sir", "madam", "ma'am", "for me", "i do", "i said", "i want to",
            "i want you to", "i would like to", "i'd like to", "can you", "could you", "would you", "will you",
            "you can", "जी",
        )
        /** What goes with an "okay" that is an answer. */
        private val CALM = phrases(
            "um", "umm", "uh", "uhh", "hmm", "mm", "oh", "ah", "please", "great", "perfect", "cool", "ji", "जी", "bro", "bhai",
            "yaar", "man", "dude", "buddy", "sir", "madam", "ma'am", "for me", "you can",
        )
        /** More was coming: "yes, and", "yes, can you". */
        private val CUT_SHORT = Regex("(?:^| )(?:and|so|just|well|can you|could you|would you|will you|i want you to|i would like to|id like to|i said)$")
        /** The question's own small words mean something else in an answer: "you sure" is not "sure". */
        private val SMALL_WORDS = Regex("i|you|me|we|to|want|should|would|can|could|is|are|was|have|the|a|an|in|of|for|instead")
        private const val END_ALARM = "(?:cancel|stop) (?:(?:the|my) )?alarm"
        private const val END_IT = "(?:cancel|stop)(?: (?:it|that))?"
        /** What comes before a changed mind. */
        private val TURN = phrases(
            "actually", "instead", "rather", "i mean", "i meant", "i said", "make that", "oops",
        )
        private val REFUSED = Regex("^(?:(?:$WEAK_YES|$FILLER) )*(?:no|nope|nah|nahi) ")
        /** "Don't you dare": off, whatever follows. "Don't know" is no answer. */
        private val CALLED_OFF = Regex("^(?:(?:$WEAK_YES|$FILLER|no|nope|nah|i) )*(?:dont|do not|never|stop|cancel|forget)(?: (?!know)|$)")
        private const val PERSON = "her|him|them|that one|this one|that number|this number"
        private const val PRONOUN = "$PERSON|it|that|this"

        /** Every phrase in [said] is one of [allowed], and at least one is one of [needed]. */
        private fun only(said: String, allowed: String, needed: String): Boolean =
            // Past a dozen words it is a sentence, not an answer.
            said.isNotEmpty() && said.count { it == ' ' } < 12 &&
                Regex("(?:(?:$allowed) )+").matches("$said ") &&
                Regex("(?:^| )(?:$needed) ").containsMatchIn("$said ")

        /** "Cancel my alarm" says what it is about; "cancel it" could be the question, so that takes a yes as well. */
        private fun endsAlarm(said: String) =
            only(said, "$STRONG_YES|$WEAK_YES|$FILLER|$END_ALARM|$END_IT", "$END_ALARM|$END_IT") &&
                Regex("(?:^| )(?:(?:$STRONG_YES) |$END_ALARM(?: |$))").containsMatchIn(said)

        private fun isYes(said: String, tool: String?, echo: List<String>, verbs: String = verbs(tool)): Boolean {
            // "Call it" may be the start of "call it off".
            val yes = "$STRONG_YES|(?:$verbs) (?:${if (tool == "call_contact") PERSON else PRONOUN})" + doingIt(tool)
            val names = echo.filterNot(SMALL_WORDS::matches).ifEmpty { listOf("-") }.joinToString("|")
            if (only(said, "$yes|$WEAK_YES|$FILLER|(?:$verbs) (?:$PRONOUN)|$verbs|(?:the )?(?:$names)", yes)) return !CUT_SHORT.containsMatchIn(said)
            // "Okay" also starts sentences, says goodbye ("okay, thanks") and answers someone in the
            // room ("okay, mom"). Alone or as "okay, call mom" it is a yes.
            return Regex("(?:(?:$CALM) )*(?:$WEAK_YES) (?:(?:$WEAK_YES|$CALM) )*(?:(?:$verbs) (?:(?:$names) )+(?:(?:$CALM|now) )*)?")
                .matches("$said ")
        }

        private fun isNo(said: String, verbs: String, echo: List<String>): Boolean {
            // A lone "know" is how recognizers often write "no".
            if (said == "know") return true
            val around = listOf(NO, WEAK_YES, FILLER, AROUND_NO, HOLD, TURN, verbs, PRONOUN).or(echo)
            // "Yes, no" ends on the no. "No, yes" could be either, so it is asked again.
            return only(said, around, NO) || only(said, "$around|$STRONG_YES", NO) && Regex("(?:^| )(?:$NO)$").containsMatchIn(said)
        }

        /** "No, wait" keeps the question open; "wait, no" ends it. */
        private fun isWait(said: String) =
            only(said, "$HOLD|$FILLER|$WEAK_YES|no", HOLD) && !said.endsWith(" no")

        private fun List<String>.or(more: List<String>) = (this + more).joinToString("|")

        private fun verbs(tool: String?) =
            when (tool) {
                // "Call her" is often heard as "caller".
                "call_contact" -> "call|phone|ring|dial|caller|calling|open"
                "open_app" -> "open|launch|start"
                "message_contact" -> "send|message|text|write|open"
                "turn_off_alarm" -> "disable|remove|delete"
                else -> "open|send|start|play|pay|book|share|mark|add|log|save|put|tick|finish"
            }

        /** A yes in the words of the thing itself, where a verb and "it" aren't enough. */
        private fun doingIt(tool: String?) =
            when (tool) {
                "turn_off_alarm" -> "|(?:turn|switch|shut) (?:it|that|(?:the|my) alarm) off|(?:turn|switch|shut) off (?:it|that|(?:the|my) alarm)"
                "set_habit_done", "finish_task" ->
                    "|(?:mark|tick|check) (?:it|that) (?:off|done|as done)|(?:i )?(?:did|finished|completed) (?:it|that)|its done|thats done"
                AssistantToolDefinitions.SAVE_FROM_SCREEN -> "|(?:add|put|save) (?:it|that) (?:to|in|on) (?:the|my) (?:list|tasks)"
                else -> ""
            }

        /**
         * Words an answer may repeat back: the question's own, minus anything
         * that could turn the answer around. With several choices, a choice's
         * name is a pick, never a filler. A quoted message is not the question,
         * and neither is who or what wasn't found: "yes, call Rohit" is no yes
         * to "I can't find Rohit. Do you want me to call Mohit instead?".
         */
        private fun echoOf(question: AskedQuestion): List<String> {
            val choices = question.choices.flatMap { words("${it.label} ${it.detail}").split(' ') }
            val asked = words(question.text.replace(ABSENT, "").replace(Regex("[\"“][^\"”]*[\"”]"), " ")).split(' ')
            val alias = if (question.alias.isEmpty() || ABSENT.containsMatchIn(question.text)) emptyList() else words("my ${question.alias}").split(' ')
            val risky = Regex("$NO|$HOLD|$TURN|not|never|or")
            return (if (question.choices.size > 1) asked - choices.toSet() else asked + choices + alias)
                .plus(words(question.botName).split(' '))
                .filter { it.isNotEmpty() && !risky.matches(it) }
                .distinct()
        }

        private val ABSENT = Regex("^I (?:can't find|don't see) .*?\\. (?=(?:Do|Should|Which) )")

        /**
         * The only choice called by name: "WhatsApp" for "Open WhatsApp". A
         * phone call needs a real yes or its button's full name, and the end of
         * the question is never an answer: it may be the phone hearing itself.
         */
        private fun namesOnlyChoice(said: String, question: AskedQuestion): Boolean {
            val choice = question.choices.singleOrNull() ?: return false
            if (" ${words(question.spoken)}".endsWith(" $said")) return false
            if (words(choice.label) == said) return ' ' in said
            return question.tool != "call_contact" && namedApp(listOf(choice), said) != null
        }

        private val START = phrases(
            "the", "use", "call", "dial", "ring", "open", "pick", "choose", "select", "take", "try", "go with",
            "let's go with", "make it", "i want", "i'll take", "i meant", "i mean", "it's", "that's", "my",
        )
        private val LEAD = START + "|" + phrases(
            "with", "on", "in", "via", "through", "send it", "send", "it is", "her", "his", "their", "one", "number",
            "phone", "app", "option", "contact", "to",
        )
        private val ORDINAL = Regex(
            "(?:(?:number|option) )?(first|1st|second|2nd|2|two|third|3rd|3|three|fourth|4th|4|four|last)(?: (?:one|option|number|contact|app))?|" +
                // "One" alone is often "one second" cut short.
                "(?:number|option) (one|1)"
        )
        private val KINDS = mapOf("cell" to "mobile", "cellphone" to "mobile", "office" to "work", "house" to "home")

        /** [said] without the words around a choice: "no, the second one please" is "second one". */
        private fun core(said: String) =
            said.replace(REFUSED, "")
                // "Four oh two one".
                .replace(Regex("(?<=\\S )oh?(?= \\S)"), "zero")
                .without("$FILLER|$STRONG_YES|$WEAK_YES|$TURN")

        private fun ordinal(said: String) = ORDINAL.matchEntire(core(said).without(START))

        private fun isOrdinal(said: String) = ordinal(said) != null

        /** The one choice an answer names, or null when none or several fit. */
        private fun pick(said: String, question: AskedQuestion): Pick? {
            val choices = question.choices
            if (NOT_THAT.containsMatchIn("$said ")) return null
            ordinal(said)?.let { match ->
                return when (match.groupValues.drop(1).first(String::isNotEmpty)) {
                    "first", "1st", "1", "one" -> choices.first()
                    "second", "2nd", "2", "two" -> choices.getOrNull(1)
                    "third", "3rd", "3", "three" -> choices.getOrNull(2)
                    "last" -> choices.last()
                    else -> choices.getOrNull(3)
                }?.let(::Pick)
            }
            val answer = core(said)
            digits(answer)?.let { ending ->
                return choices.singleOrNull { "${it.label} ${it.detail}".filter(Char::isDigit).endsWith(ending) }?.let(::Pick)
            }
            val wanted = answer.without(LEAD).split(' ').filter(String::isNotEmpty).map { KINDS[it] ?: it }
            if (wanted.isEmpty()) return null
            val named = choices.associateWith { words("${it.label} ${it.detail}").split(' ') }
            val exact = named.filterValues { it.containsAll(wanted) }.keys
            if (exact.isNotEmpty()) return exact.singleOrNull()?.let(::Pick)
            // The wrong app is a tap away from the right one. The wrong person's phone has already rung.
            val call = question.tool == "call_contact"
            return closest(wanted, named)?.let { Pick(it, sure = !call) }
                ?: if (call) null else namedApp(choices, wanted.joinToString(" "))?.let(::Pick)
        }

        private val NOT_THAT = Regex("(?:^| )(?:not|dont|never|except|neither|or) ")

        /** "Rahul Gandhi" when two other Rahuls were offered: someone else, to be looked up. */
        private fun otherPerson(said: String, question: AskedQuestion): String? {
            if (question.tool != "call_contact" || NOT_THAT.containsMatchIn("$said ")) return null
            val name = core(said).without(LEAD).split(' ')
            val offered = question.choices.flatMap { words(it.label).split(' ') } - setOf("mobile", "work", "home", "ending")
            return name.joinToString(" ").takeIf { name.size in 2..4 && name.first() in offered && !offered.containsAll(name) }
        }

        /** A misheard name still counts when it is close to one choice and clearly further from the rest. */
        private fun closest(wanted: List<String>, named: Map<AssistantChoice, List<String>>): AssistantChoice? {
            val scored = named.map { (choice, names) ->
                val byWord = wanted.sumOf { word -> names.maxOf { VoiceMatcher.similarity(word, it) } } / wanted.size
                choice to maxOf(byWord, VoiceMatcher.similarity(wanted.joinToString(""), words(choice.label).replace(" ", "")))
            }.sortedByDescending { it.second }
            return scored.first().takeIf { it.second >= 75 && it.second - scored[1].second >= 15 }?.first
        }

        /** Knows short names like "gpay", which spelling alone doesn't. */
        private fun namedApp(choices: List<AssistantChoice>, said: String): AssistantChoice? {
            // "Open WhatsApp" is offered as a chip; "WhatsApp" names it.
            val options = choices.map { AppOption(it.id, it.label, listOf(it.label, it.label.removePrefix("Open "))) }
            val pick = AppPicker.pick(options, said.without(LEAD)) as? AppPick.One ?: return null
            return choices.first { it.id == pick.app.packageName }
        }

        /** The digits in "ending 4321" or "four three two one"; null when it isn't about digits. */
        private fun digits(answer: String): String? {
            val tail = Regex("(?:^|.* )(?:ending|ends|last(?: (?:four|4))?|digits)(?: (?:in|with|is|digits))* (.+)")
                .matchEntire(answer)?.groupValues?.get(1)
            val number = AssistantCommandRouter.numbers(tail ?: answer).replace(" ", "")
            return number.takeIf { it.length >= 2 && it.all(Char::isDigit) }
        }

        private fun String.without(phrases: String) =
            replace(Regex("(?<= |^)(?:$phrases)(?= |$)"), " ").replace(Regex(" +"), " ").trim()

        private val REQUEST = Regex(
            "(?:call|phone|dial|ring|open|launch|start|set|add|create|make|remind|wake|text|message|whatsapp|send|email|play|resume|skip|" +
                "turn|switch|enable|disable|show|tell|find|search|look|navigate|take|book|pay|share|read|check|mark|log|schedule|" +
                "translate|define|calculate|what|whats|who|whos|when|where|wheres|why|how|hows) .+|" +
                "(?:is|are|was|will|does|did|do|can|could|should|which) \\S+ .+"
        )

        private fun instead(text: String, said: String, question: AskedQuestion, echo: List<String>): Instead? {
            val spoken = words("${question.text} ${question.spoken}").split(' ').toSet()
            val fresh = said.split(' ').count { it !in spoken }
            // The question repeated back, by the user or by the phone hearing itself, is no request.
            if (fresh == 0 || fresh == 1 && said.count { it == ' ' } >= 3) return null
            val raw = text.trim().split(Regex("\\s+"))
            fun prefix(index: Int) = words(raw.take(index).joinToString(" "))
            fun rest(index: Int) = raw.drop(index).joinToString(" ").replace(INSTEAD, "")
            fun String.isAll(phrases: String) = isEmpty() || Regex("(?:(?:$phrases) )+").matches("$this ")
            val before = listOf(NO, STRONG_YES, WEAK_YES, FILLER, HOLD, TURN, "but")
            // "Don't call Dad" must never become "call Dad".
            val starts = (0..minOf(raw.lastIndex, 10)).filterNot { NEGATED.containsMatchIn(prefix(it)) }
            starts.firstOrNull {
                prefix(it).isAll(before.or(echo)) && AssistantCommandRouter.parse(rest(it), question.botName) != null
            }?.let { return Instead(rest(it), corrects = false) }
            // Nothing the phone can run by itself: what follows "no" or "actually" may still be a request.
            val index = starts.lastOrNull { prefix(it).isAll(before.joinToString("|")) } ?: return null
            val request = words(rest(index))
            if (request.isAll("$STRONG_YES|$WEAK_YES|$FILLER") || Regex("(?:${verbs(question.tool)}) (?:$PRONOUN)").matches(request)) return null
            if (REQUEST.matches(request)) return Instead(rest(index), corrects = false)
            val corrects = INSTEAD.containsMatchIn(text) ||
                Regex("(?:^| )(?:no|nope|nah|nahi|$TURN) ").containsMatchIn("${prefix(index)} ")
            return if (corrects) Instead(rest(index), corrects = true) else null
        }

        private val INSTEAD = Regex("[,.\\s]+(?:instead|rather)[.!?]*$", RegexOption.IGNORE_CASE)
        private val NEGATED = Regex("(?:^| )(?:dont|do not|not|never|mat)$")
    }
}
