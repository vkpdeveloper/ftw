package com.vkpdeveloper.ftw.actions

import android.icu.text.Transliterator
import android.os.Build
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.assistant.VoiceMatcher
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.helper.PhoneLine
import com.vkpdeveloper.ftw.helper.Person
import java.text.Normalizer
import java.util.Locale

/** Who a spoken name means. Whoever it is, they are named in a question before anything happens. */
internal sealed interface Who {
    data class One(val person: Person) : Who

    /** The name fits all of these equally well. */
    data class Several(val people: List<Person>) : Who

    /** Nobody has that name; these only sound like it, so the question must say so. */
    data class Near(val people: List<Person>) : Who

    data object Nobody : Who
}

/**
 * Finds the person meant by a spoken name. An exact name always wins, then a
 * family word ("mom" is "Mummy", "Maa" or "Mom Jio"), then part of a name,
 * then a name that sounds alike.
 */
internal object PeopleMatch {
    const val MAX_CHOICES = 4

    private const val EXACT = 100
    /** The same letters, apart from emoji, accents and spaces. */
    private const val SAME_LETTERS = 99
    private const val OWN_WORD = 98
    /** Every word said is in the name. */
    private const val PART = 95
    private const val OWN_FAMILY = 90
    private const val WORD_AND_NAME = 85
    /** At this score and up the name is taken as meant; below it is only close. */
    private const val STRONG = 81
    private const val CLOSE = 65
    /** One letter off in "Tom" is another person. */
    private const val CLOSE_SHORT = 75
    private const val SHORT = 3
    private const val NEAR_BEST = 15

    // First, because the word lists below are read with them.
    // Accents, joiners, and the marks that color an emoji: Android counts those as part of a word.
    private val ignored = Regex("[\\u0300-\\u036F\\u20D0-\\u20FF\\uFE00-\\uFE0F\\p{Cf}]+")
    private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val indic = '\u0900'..'\u0D7F'

    /** [others] are the recognizer's other guesses at the same words: they can suggest someone, never decide. */
    fun find(people: List<Person>, said: String, others: List<String> = emptyList()): Who {
        val whole = pick(people, said)
        // A contact really saved as "Rahul Office" comes before Rahul's office number.
        if (whole is Who.One || whole is Who.Several) return whole
        val name = nameIn(said)
        val direct = if (name == said) whole else pick(people, name)
        if (direct is Who.One || direct is Who.Several || familyWord(Name(name).words) != null) return direct
        others.forEach { other ->
            when (val guess = pick(people, nameIn(other))) {
                is Who.One -> return Who.Near(listOf(guess.person))
                is Who.Several -> return Who.Near(guess.people)
                else -> Unit
            }
        }
        // "Rahul Gandhi" when only other Rahuls are saved: they are offered, and the question says he wasn't found.
        if (direct is Who.Nobody && ' ' in name)
            listOf(name.substringBeforeLast(' '), name.substringAfter(' ')).filterNot { it.equals("the", ignoreCase = true) }.forEach { part ->
                when (val guess = pick(people, part)) {
                    is Who.One -> return Who.Near(listOf(guess.person))
                    is Who.Several -> return Who.Near(guess.people.take(MAX_CHOICES))
                    else -> Unit
                }
            }
        return direct
    }

    /** The number asked for along with the name, or the one most likely meant. Null: ask. */
    fun line(person: Person, said: String): PhoneLine? {
        val asked = askedLines(person, said)
        return if (asked.isNullOrEmpty()) person.likelyLine else asked.singleOrNull()
    }

    /** "mom's work number", "rahul 3210"; null when no number was named, or it isn't clear which. */
    fun askedLine(person: Person, said: String): PhoneLine? = askedLines(person, said)?.singleOrNull()

    /** "a work number" when [said] asks for one [person] doesn't have, so another is never called without a word. */
    fun missingLine(person: Person, said: String): String? {
        if (askedLines(person, said)?.isEmpty() != true) return null
        val word = (ending.find(said) ?: numberWords.find(said))?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        return when {
            // Saved as "Rahul Office": the word was his name.
            word == null || word in Name(person.name).words -> null
            word.all(Char::isDigit) -> "a number ending $word"
            word == "office" -> "an office number"
            else -> "a $word number"
        }
    }

    /** Null when no number was named, empty when [person] doesn't have it. */
    private fun askedLines(person: Person, said: String): List<PhoneLine>? {
        ending.find(said)?.let { match -> return person.lines.filter { it.lastDigits == match.groupValues[1] } }
        val type = when (val wanted = numberWords.find(said)?.groupValues?.get(1)?.lowercase(Locale.ROOT)) {
            null -> return null
            "cell" -> "mobile"
            "office" -> "work"
            else -> wanted
        }
        return person.lines.filter { it.type == type }.ifEmpty { person.lines.filter { type in it.type } }
    }

    /** Whether [said] is only a family word, like "mom", which may be saved as another one, like "Maa". */
    fun isRelation(said: String) = familyWord(Name(nameIn(said)).words) != null

    /** "my mom's work number" is "mom", "sharma ji" is "sharma", "rahul bhai" is "rahul". */
    fun nameIn(said: String): String =
        said.trim().replace(whose, "").replace(manner, "").replace(ending, "").replace(numberWords, "").replace(tail, "")
            .ifBlank { said }

    private val tail = Regex("(?:['\u2019]s)? (?:(?:phone )?number|phone)$|['\u2019]s$|[ -]ji$", RegexOption.IGNORE_CASE)
    /** What people add after a name without meaning it as one. A contact saved with it comes first. */
    private val manner = Regex(
        "(?: (?:again|now|quickly|fast|please|na|ko|karo|karna|kar do|bhai|bhaiya|didi|uncle|aunty|auntie|sir|madam|ma'am|bro|yaar))+$",
        RegexOption.IGNORE_CASE,
    )

    private val ending = Regex(",? (?:number )?(?:ending )?(?:in |with )?(\\d{4})$", RegexOption.IGNORE_CASE)
    private val whose = Regex("^(?:my|our|meri|mera|mere) ", RegexOption.IGNORE_CASE)
    private val numberWords = Regex(
        "(?:['\u2019]s)?(?: (?:on|at))?(?: (?:his|her|their|the))? (mobile|cell|work|office|home)(?: phone)?(?: number)?$",
        RegexOption.IGNORE_CASE,
    )

    private fun pick(people: List<Person>, said: String): Who {
        val query = Name(said)
        val scored = people.map { it to score(query, Name(it.name)) }.filter { it.second > 0 }
        val best = scored.maxOfOrNull { it.second } ?: return Who.Nobody
        val fits = scored
            .filter { (_, score) -> if (best >= STRONG) score == best else score >= best - NEAR_BEST }
            .sortedWith(compareByDescending<Pair<Person, Int>> { it.second }.thenByDescending { it.first.starred })
            .map { it.first }
        return when {
            best < STRONG -> Who.Near(fits.take(MAX_CHOICES))
            fits.size == 1 -> Who.One(fits.single())
            else -> Who.Several(fits)
        }
    }

    private fun score(said: Name, name: Name): Int {
        if (said.words.isEmpty() || name.words.isEmpty()) return 0
        if (said.raw.equals(name.raw, ignoreCase = true)) return EXACT
        if (said.joined == name.joined || said.latin.joinToString("") == name.latin.joinToString("")) return SAME_LETTERS
        val family = familyWord(said.words)
        // Letters say nothing here: "Tom" is one letter from "Mom" and a stranger.
        if (family != null) return familyScore(family, name.words.map(::root))
        if (name.words.containsAll(said.words) || name.latin.containsAll(said.latin)) return PART
        val whole = VoiceMatcher.score(said.latin.joinToString(""), name.latin.joinToString(""))
        val byWord = said.latin.sumOf { word -> name.latin.maxOf { VoiceMatcher.score(word, it) } } / said.latin.size - 10
        val score = maxOf(whole, byWord)
        val floor = if (said.joined.length <= SHORT) CLOSE_SHORT else CLOSE
        return if (score >= floor) score else 0
    }

    private fun familyScore(said: String, name: List<String>): Int {
        val same = relations.filter { said in it }.flatten().toSet()
        val word = if (said in name) said else name.firstOrNull { it in same } ?: return 0
        val rest = name.filterNot { it == word || it in fillers }
        val others = rest.filterNot { it == "s" }
        return when {
            others.isEmpty() -> if (word == said) OWN_WORD else OWN_FAMILY
            // "Mom's Kitchen" is a place.
            rest.size > others.size -> 0
            // "Mom Sunita" is her, "Mummy Sunita" may be. "Aarav Mummy" is Aarav's mother.
            name.first() == word -> if (word == said) WORD_AND_NAME else CLOSE
            else -> if (word == said) CLOSE else 0
        }
    }

    /** "mom" in "mom", "my mom" and "mummy ji"; null for anything that is not only a family word. */
    private fun familyWord(words: List<String>): String? =
        words.filterNot { it in fillers }.singleOrNull()?.let(::root)?.takeIf { word -> relations.any { word in it } }

    /** "mataji" and "papaji" are "mata" and "papa", said politely. */
    private fun root(word: String): String =
        listOf("ji", "जी").firstOrNull { word.endsWith(it) && word.length > it.length + 2 }?.let(word::removeSuffix) ?: word

    /**
     * Words for the same relation. One word can be in two sets: "grandma" is
     * "dadi" or "nani", but those two are different people. "mama" is left out:
     * mother in English, uncle in Hindi.
     */
    private val relations = listOf(
        setOf("mom", "mum", "mommy", "mummy", "mumma", "momma", "mother", "ma", "maa", "amma", "ammi", "aai", "mata", "माँ", "मां", "मा", "मम्मी", "अम्मा", "अम्मी", "आई", "माता"),
        setOf("dad", "daddy", "father", "papa", "pappa", "pa", "abba", "abbu", "appa", "baba", "bapu", "pita", "पापा", "पिता", "बाबा", "अब्बा", "अब्बू"),
        setOf("brother", "bro", "bhai", "bhaiya", "bhaiyya", "bhaia", "भाई", "भैया"),
        setOf("sister", "sis", "didi", "behen", "behan", "bahan", "behna", "दीदी", "बहन"),
        setOf("wife", "wifey", "biwi", "patni", "पत्नी", "बीवी"),
        setOf("husband", "hubby", "pati", "पति"),
        setOf("grandma", "grandmother", "granny", "dadi", "daadi", "दादी"),
        setOf("grandma", "grandmother", "granny", "nani", "naani", "नानी"),
        setOf("grandpa", "grandfather", "grandad", "granddad", "dada", "daada", "दादा"),
        setOf("grandpa", "grandfather", "grandad", "granddad", "nana", "naana", "नाना"),
    ).map { set -> set.map { Name(it).joined }.toSet() }

    /** Words around a family word that don't make it someone else's: whose, which SIM, which phone. */
    private val fillers = setOf(
        "my", "our", "meri", "mera", "mere", "ji", "dear", "dearest", "sweet", "lovely", "love", "best", "मेरी", "मेरे", "मेरा", "जी",
        "jio", "airtel", "vi", "voda", "vodafone", "idea", "bsnl", "sim", "sim1", "sim2", "1", "2",
        "mobile", "phone", "cell", "number", "no", "new", "old", "home", "ghar", "work", "office", "personal", "whatsapp", "wa",
    ).map { Name(it).joined }.toSet()

    /** A name as compared: lower case words with no emoji or accents, and the same in Latin letters. */
    private class Name(val raw: String) {
        val words: List<String> = plainWords(raw)
        val joined = words.joinToString("")
        val latin: List<String> by lazy { words.map(::toLatin) }
    }

    /** Vowel signs of Hindi and its neighbours are kept: without them राम and रमा are one name. */
    private fun plainWords(value: String): List<String> =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFKD)
            .lowercase(Locale.ROOT)
            .replace(ignored, "")
            .split(separators)
            .filter { word -> word.any(Char::isLetterOrDigit) }

    /** "राहुल" as "rahul", so a name heard in one script finds a contact saved in another. */
    private fun toLatin(word: String): String {
        if (word.all { it.code < 128 } || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return word
        val latin = plainWords(LatinLetters.of(word)).joinToString("")
        // Indian letters carry an "a" that is not spoken at the end of a word: "rahula".
        return if (word.last() in indic && word.last().isLetter() && latin.length > 3) latin.removeSuffix("a") else latin
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object LatinLetters {
        private val rules = Transliterator.getInstance("Any-Latin; Latin-ASCII")

        fun of(word: String): String = rules.transliterate(word)
    }
}

/** Asks who is meant when it isn't clear, and goes on with that person. */
internal object WhichPerson {
    /**
     * [verb] is "call" or "message". [sure] goes on with someone nobody was asked
     * about yet; [picked] with someone the user just chose from the question.
     */
    suspend fun settle(
        who: Who,
        said: String,
        verb: String,
        sure: suspend (Person) -> ActionResult,
        picked: suspend (Person) -> ActionResult = sure,
    ): ActionResult {
        val name = Wording.asked(PeopleMatch.nameIn(said))
        return when (who) {
            is Who.One -> sure(who.person)
            is Who.Several -> {
                // "Rahul at work" and "Rahul 3210" say which Rahul.
                who.people.filter { PeopleMatch.askedLine(it, said) != null }.singleOrNull()?.let { return sure(it) }
                val offered = who.people.take(PeopleMatch.MAX_CHOICES)
                ask(
                    if (who.people.size > offered.size) "I found ${who.people.size} people for $name. Which one should I $verb?"
                    else "Which $name should I $verb, ${names(offered)}?",
                    offered,
                    picked,
                )
            }
            is Who.Near -> ask(
                "I can't find $name. " +
                    if (who.people.size == 1) "Do you want me to $verb ${names(who.people)} instead?" else "Should I $verb ${names(who.people)}?",
                who.people,
                picked,
                guess = true,
            )
            Who.Nobody -> throw ToolInputException("contact_not_found", "I can't find $name in your contacts.")
        }
    }

    /** Goes on with the number asked for or most likely meant, or asks which. */
    suspend fun number(person: Person, said: String, verb: String, go: suspend (PhoneLine) -> ActionResult): ActionResult {
        PeopleMatch.line(person, said)?.let { return go(it) }
        val labels = Wording.lineLabels(person.lines)
        return ActionResult.Choose(
            Wording.missing(person, said) + "Which number should I $verb for ${Wording.name(person.name)}, ${Wording.either(labels.map { it.replaceFirstChar(Char::lowercaseChar) })}?",
            person.lines.zip(labels) { line, label ->
                val type = Wording.type(line)
                ActionResult.Choose.Option(label, if (label == type) "··${line.lastDigits}" else type) { go(line) }
            },
        )
    }

    private fun names(people: List<Person>) = Wording.either(Wording.labels(people).map(Wording::name))

    private fun ask(prompt: String, people: List<Person>, picked: suspend (Person) -> ActionResult, guess: Boolean = false) =
        ActionResult.Choose(
            prompt,
            people.zip(Wording.labels(people)) { person, label -> ActionResult.Choose.Option(label, Wording.detail(person)) { picked(person) } },
            guess,
        )
}

/** Names and lists the way they are said in a question. */
internal object Wording {
    /** "Mom ❤️" is said "Mom". A name that is only emoji stays as it is. */
    fun name(name: String): String =
        name.replace(emoji, "").replace(Regex("\\s+"), " ").trim().ifEmpty { name.trim() }

    /** What was asked for, as a name: "mom" is "Mom". */
    fun asked(query: String): String =
        query.trim().split(Regex("\\s+")).joinToString(" ") { word -> word.replaceFirstChar { it.titlecase(Locale.ROOT) } }

    /** "Keep", "Keep or Gmail", "Keep, Gmail or Notes". */
    fun either(options: List<String>): String =
        if (options.size < 2) options.joinToString() else options.dropLast(1).joinToString(", ") + " or " + options.last()

    fun type(line: PhoneLine) = line.type.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /** "Mobile ··3210", the small line under a choice. */
    fun detail(line: PhoneLine) = "${type(line)} ··${line.lastDigits}"

    fun detail(person: Person) = person.likelyLine?.let(::detail) ?: "${person.lines.size} numbers"

    /** Each name as saved. Two people said the same way also get their number: "Rahul mobile", "Rahul ending 3210". */
    fun labels(people: List<Person>): List<String> = people.map { person ->
        val same = people.filter { name(it.name).equals(name(person.name), ignoreCase = true) }
        if (same.size == 1) person.name
        else "${person.name} ${lineLabels(same.map(::mainLine))[same.indexOf(person)].replaceFirstChar(Char::lowercaseChar)}"
    }

    private fun mainLine(person: Person) = person.likelyLine ?: person.lines.first()

    /** "on mobile", "at work": which of [person]'s numbers, or nothing when they have only one and it wasn't [asked] for. */
    fun on(person: Person, line: PhoneLine, asked: Boolean = false): String = when {
        person.lines.size < 2 && !asked -> ""
        line.type == "other" || person.lines.count { it.type == line.type } > 1 -> " on the number ending ${line.lastDigits}"
        line.type == "work" || line.type == "home" -> " at ${line.type}"
        line.type == "mobile" -> " on mobile"
        else -> " on the ${line.type} number"
    }

    /** "I don't see a work number for Rahul. ", or nothing when the one asked for is there. */
    fun missing(person: Person, said: String): String =
        PeopleMatch.missingLine(person, said)?.let { "I don't see $it for ${name(person.name)}. " }.orEmpty()

    /** The number offered in place of a missing one: "the mobile one". */
    fun instead(person: Person, line: PhoneLine): String =
        if (line.type == "other" || person.lines.count { it.type == line.type } > 1) "the one ending ${line.lastDigits}" else "the ${line.type} one"

    /** What each number is called in a question: its type, or its last digits when two have the same type. */
    fun lineLabels(lines: List<PhoneLine>): List<String> {
        val byType = lines.map { it.type }.distinct().size == lines.size
        return lines.map { line ->
            if (byType) type(line) else "Ending ${line.lastDigits}"
        }
    }

    private val emoji = Regex("[\\p{So}\\p{Sk}\\uFE0F\\u20E3]|\\u200D(?!\\p{L})")
}
