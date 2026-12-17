package com.vkpdeveloper.ftw.helper

/**
 * How a word sounds, so Hindi typed in English letters finds what it means
 * however it is spelled: "samachar", "samaachaar" and "समाचार" all sound the
 * same, and so do "whatsapp", "watsap" and "व्हाट्सऐप".
 */
internal object SearchSounds {

    /** Devanagari written out in Latin letters ("समाचार" is "samaachaar"); other text as it is. */
    fun toLatin(word: String): String {
        if (word.none { it in '\u0900'..'\u097F' }) return word
        val out = StringBuilder(word.length * 2)
        var i = 0
        while (i < word.length) {
            val c = word[i]
            val consonant = CONSONANTS[c]
            if (consonant != null) {
                var j = i + 1
                var latin = consonant
                if (word.getOrNull(j) == NUKTA) {
                    latin = NUKTA_CONSONANTS[c] ?: consonant
                    j++
                }
                out.append(latin)
                val next = word.getOrNull(j)
                when {
                    next == VIRAMA -> j++
                    next != null && next in MATRAS -> Unit
                    // The vowel every consonant carries, left out at a word's end as Hindi says it.
                    next != null && next.isDevanagariLetter() -> out.append('a')
                }
                i = j
                continue
            }
            out.append(
                MATRAS[c] ?: VOWELS[c] ?: when (c) {
                    '\u0902', '\u0901' -> "n"
                    '\u0903' -> "h"
                    in '\u0966'..'\u096F' -> ('0' + (c - '\u0966')).toString()
                    else -> c.toString()
                },
            )
            i++
        }
        return out.toString()
    }

    /**
     * The word's sound, spelling folded: long vowels short ("aa" a, "ee" i),
     * aspiration gone ("kh" k, "bh" b), "ph" f, "w" v, "z" j, "q" and a hard
     * "c" k, doubled letters single. Vowels stay.
     */
    fun sound(word: String): String {
        val w = toLatin(word)
        val out = StringBuilder(w.length)
        fun put(ch: Char) {
            if (out.isEmpty() || out[out.length - 1] != ch) out.append(ch)
        }
        var i = 0
        while (i < w.length) {
            val c = w[i]
            val next = w.getOrNull(i + 1)
            when (c) {
                'a', 'o' -> put(c)
                'e' -> if (next == 'e') { put('i'); i++ } else put('e')
                'i' -> put('i')
                'u' -> put('u')
                'y' -> if (next == null || next !in VOWEL_LETTERS) put('i') else put('y')
                'h' -> if (out.isEmpty() || out[out.length - 1] in VOWEL_LETTERS) put('h')
                'c' -> if (next == 'h') { put('c'); i++; if (w.getOrNull(i + 1) == 'h') i++ } else put('k')
                'p' -> if (next == 'h') { put('f'); i++ } else put('p')
                'q' -> put('k')
                'x' -> { put('k'); put('s') }
                'z' -> put('j')
                'w' -> put('v')
                else -> if (c.isLetterOrDigit()) put(c)
            }
            // "oo" is "u", after the first 'o' went in.
            if (c == 'o' && next == 'o') {
                out.setCharAt(out.length - 1, 'u')
                i++
            }
            i++
        }
        return out.toString()
    }

    /**
     * Only the consonants of [sound], which carry most of a word in Hindi
     * written in English: "smchr" for every spelling of samachar. A word that
     * starts with a vowel keeps a mark for it, so "ola" and "la" differ.
     */
    fun skeleton(sound: String): String {
        if (sound.isEmpty()) return sound
        val out = StringBuilder(sound.length)
        if (sound[0] in VOWEL_LETTERS) out.append('_')
        sound.forEach { if (it !in VOWEL_LETTERS) out.append(it) }
        return out.toString()
    }

    /**
     * [name] starts with [typed], letter for letter, where the flapped ड़ ("R"
     * here) is typed as either d or r: "ghadi" and "ghari" are both घड़ी.
     */
    fun startsLike(name: String, typed: String): Boolean {
        if (typed.length > name.length) return false
        for (i in typed.indices) {
            val a = name[i]
            val b = typed[i]
            if (a != b && !(a == 'R' && (b == 'd' || b == 'r')) && !(b == 'R' && (a == 'd' || a == 'r'))) return false
        }
        return true
    }

    /** Consonants in a skeleton, its vowel mark left out. */
    fun consonants(skeleton: String): Int = skeleton.count { it != '_' }

    /**
     * English words for what a Hindi word typed in any spelling names, so
     * "ghadi" finds Clock and "mausam" Weather. Keyed by [sound].
     */
    fun meanings(word: String): List<String> {
        val key = sound(word)
        if (key.length < 3) return emptyList()
        HINDI_WORDS[key]?.let { return it }
        // Still typing a long word: "samach" is on its way to samachar.
        if (key.length < 4) return emptyList()
        return HINDI_WORDS.entries.firstOrNull { it.key.startsWith(key) }?.value.orEmpty()
    }

    private val HINDI_WORDS: Map<String, List<String>> by lazy {
        val clock = listOf("clock", "alarm")
        val news = listOf("news")
        val music = listOf("music")
        val photos = listOf("photos", "gallery")
        val pay = listOf("pay", "wallet")
        val calculator = listOf("calculator")
        val calendar = listOf("calendar")
        val books = listOf("books")
        val shop = listOf("shopping", "store")
        val entries = listOf(
            listOf("ghadi", "ghari", "घड़ी", "samay", "समय") to clock,
            listOf("mausam", "मौसम") to listOf("weather"),
            listOf("samachar", "समाचार", "khabar", "khabren", "खबर", "ख़बर", "खबरें") to news,
            listOf("sandesh", "संदेश", "सन्देश") to listOf("messages"),
            listOf("sangeet", "संगीत", "gaana", "gaane", "गाना", "गाने") to music,
            listOf("tasveer", "tasveeren", "तस्वीर", "तस्वीरें", "chitra", "चित्र") to photos,
            listOf("naksha", "नक्शा", "नक़्शा") to listOf("maps"),
            listOf("paisa", "paise", "पैसा", "पैसे", "bhugtan", "भुगतान") to pay,
            listOf("khata", "खाता") to listOf("bank"),
            listOf("hisaab", "हिसाब", "ganak", "गणक", "ganit", "गणित") to calculator,
            listOf("sampark", "संपर्क", "सम्पर्क") to listOf("contacts"),
            listOf("dukaan", "दुकान", "kharidari", "खरीदारी", "ख़रीदारी") to shop,
            listOf("railgadi", "रेलगाड़ी") to listOf("rail", "train"),
            listOf("kitaab", "किताब", "pustak", "पुस्तक") to books,
            listOf("tareekh", "तारीख", "तारीख़", "panchang", "पंचांग") to calendar,
            listOf("chitthi", "चिट्ठी", "patra", "पत्र") to listOf("mail"),
            listOf("awaaz", "आवाज़", "आवाज") to listOf("recorder"),
            listOf("filmein", "फ़िल्में", "फिल्में") to listOf("movies", "video"),
        )
        buildMap { entries.forEach { (words, english) -> words.forEach { put(sound(it), english) } } }
    }

    private val VOWEL_LETTERS = setOf('a', 'e', 'i', 'o', 'u')

    private const val VIRAMA = '\u094D'
    private const val NUKTA = '\u093C'

    private fun Char.isDevanagariLetter() = this in '\u0904'..'\u0939' || this in '\u0958'..'\u0961'

    private val CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'ळ' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        // Precomposed nukta letters, should any survive normalizing.
        '\u0958' to "q", '\u0959' to "kh", '\u095A' to "g", '\u095B' to "z",
        '\u095C' to "R", '\u095D' to "Rh", '\u095E' to "f", '\u095F' to "y",
    )

    private val NUKTA_CONSONANTS = mapOf(
        'क' to "q", 'ख' to "kh", 'ग' to "g", 'ज' to "z", 'ड' to "R", 'ढ' to "Rh", 'फ' to "f", 'य' to "y",
    )

    private val MATRAS = mapOf(
        'ा' to "aa", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo", 'ृ' to "ri",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॅ' to "e", 'ॉ' to "o",
    )

    private val VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo", 'ऋ' to "ri",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऍ' to "e", 'ऑ' to "o",
    )
}
