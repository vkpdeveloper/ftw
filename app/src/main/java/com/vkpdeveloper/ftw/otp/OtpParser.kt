package com.vkpdeveloper.ftw.otp

/** A one-time code from an SMS. [code] is exactly as sent; [brand] is null when nothing names the sender. */
data class Otp(val code: String, val brand: String?) {
    /** What Copy puts on the clipboard: "123-456" pastes as "123456", anything else as sent. */
    val copyText: String
        get() = if (SPLIT_NUMBER.matches(code)) code.filter(Char::isDigit) else code

    private companion object {
        val SPLIT_NUMBER = Regex("""\d+[- ]\d+""")
    }
}

/**
 * Finds the one-time code in an SMS, or null when there isn't one.
 *
 * A message counts only when it names a code ("OTP", "verification code",
 * "<#>", "is your … code", Hindi and Hinglish forms) and a 4 to 8 digit token
 * sits near that cue. Amounts, card and account endings, references, phone
 * numbers, dates and times are skipped, so bank alerts that only say "never
 * share your OTP" don't count. Pure Kotlin so it tests off-device.
 */
object OtpParser {
    /** How far a code may sit from a strong cue ("OTP"), and from a bare "code". */
    private const val STRONG_REACH = 120
    private const val WEAK_REACH = 40
    private const val LETTER_CODE_REACH = 30

    private val STRONG_CUES = listOf(
        Regex("""\bO\.?T\.?P\.?s?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bone[\s-]*time[\s-]*(?:password|passcode|pass\s+code|pin|code)\b""", RegexOption.IGNORE_CASE),
        Regex(
            """\b(?:verification|verify|security|secret|login|log[\s-]?in|sign[\s-]?in|auth|authentication|authori[sz]ation|confirmation|activation|access|2fa)\s+(?:code|pin)\b""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\bpass\s*code\b|\btemporary\s+password\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:login|log\s*in|sign\s*in|secret)\s+pin\b|\bpin\s+(?:for|to)\s+(?:login|log\s*in|sign\s*in|verif\w*)""", RegexOption.IGNORE_CASE),
        // "Use 619204 to verify your account", "Enter code 4821 to sign in"
        Regex("""\b(?:use|enter)\s+(?:the\s+)?(?:code\s+)?\S+\s+to\s+(?:verify|log|sign|confirm|complete|continue|reset)""", RegexOption.IGNORE_CASE),
        Regex("""<#>"""),
        Regex("""ओटीपी|ओ\.टी\.पी|वन\s*टाइम\s*पासवर्ड|सत्यापन\s*कोड|गुप्त\s*कोड|पासकोड"""),
    )

    /** A bare "code" ("Your Uber code is 1234", "aapka code 1234 hai") reaches less far. */
    private val WEAK_CUES = listOf(
        Regex("""\bcode\b""", RegexOption.IGNORE_CASE),
        Regex("""कोड"""),
    )

    /** Words before "code" that make it something other than a one-time code. */
    private val NOT_A_CODE_WORDS = Regex(
        """\b(?:promo|coupon|referral|refer|discount|voucher|gift|offer|reward|cashback|booking|tracking|order|product|item|postal|zip|pin|area|std|country|ifsc|swift|micr|branch|qr|bar|error|status|reason|response|plan|scheme|dress|hsn|sac|mcc|invite)\b[^.]{0,20}$""",
        RegexOption.IGNORE_CASE,
    )

    /** "No OTP needed" and friends don't announce a code. */
    private val NEGATED_BEFORE = Regex("""\b(?:no|without)\s+$""", RegexOption.IGNORE_CASE)
    private val NEGATED_AFTER = Regex("""^[\s-]*(?:not\s+(?:required|needed)|free\b|less\b)""", RegexOption.IGNORE_CASE)

    /**
     * A code token: "482913", "482-913", "482 913", "G-482913" (Google's
     * prefix, dropped), or a 4 to 8 character capital-letter-and-digit code.
     * The edges keep it from being part of a longer or grouped number
     * ("1800 202 6161"), an amount, a date or time, a URL, a masked "*1234"
     * or "#1234".
     */
    private val CANDIDATE = Regex(
        """(?<![\p{L}\p{N}.,/*#₹${'$'}+@_\-])(?<!\d[- ])(?:([A-Z]{1,3})-)?(\d{3,4}[- ]\d{3,4}|\d{4,8}|(?=[A-Z\d]*\d[A-Z\d]*\d)(?=[A-Z\d]*[A-Z])[A-Z\d]{4,8})(?![\p{L}\p{N}_@]|[.,:/]\d|[- ]\d)"""
    )

    /** Words right before a number that make it an amount, an account, a reference, a phone number… */
    private val NOT_A_CODE_BEFORE = Regex(
        """(?:\b(?:rs|inr|usd|eur|gbp|aed|amt|amount|bal|balance|avl|limit|emi|a/c|ac|acct|account|card|ending(?:\s+(?:with|in))?|ends(?:\s+(?:with|in))?|no|number|ref|reference|txn|utr|rrn|order|id|awb|tracking|pnr|call|dial|sms|to|block|helpline|care|toll[\s-]?free|ph|phone|mob|mobile|whatsapp|cashback|upto|save|pincode|pin\s*code|flight|train|bus|seat|coach|room|flat|plot|house|sector|x{2,})|[*₹${'$'}#])[\s.:#-]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Units right after a number: it's a quantity, not a code. */
    private val NOT_A_CODE_AFTER = Regex(
        """^\s*(?:rs\b|inr\b|rupees|/-|mins?\b|minutes|hrs?\b|hours?\b|secs?\b|seconds|days?\b|months?\b|years?\b|kms?\b|kg\b|gb\b|mb\b|%|points|pts\b|coins|steps|am\b|pm\b|ist\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val MONTH_BEFORE = Regex(
        """\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?\s*,?\s*(?:\d{1,2}\s*,?\s*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val YEAR = Regex("""(?:19|20)\d\d""")

    /** Letter codes that are really masks ("XX1234"), amounts ("INR500") or units ("10GB"). */
    private val NOT_A_LETTER_CODE = Regex(""".*XX.*|(?:INR|RS|USD)\d+|\d+(?:GB|MB|KM|KG|AM|PM|HRS?|MINS?)""")
    private val PROMO = Regex(
        """%\s*off|\bcashback\b|\bcoupon\b|\bpromo\b|\bdiscount\b|\bvoucher\b|\boffer\b|\bsale\b|\bflat\s+\d+""",
        RegexOption.IGNORE_CASE,
    )

    private val DASHES = Regex("""[\u2010-\u2015\u2212]""")
    private val SPACES = Regex("""\s+""")

    private class Cue(val start: Int, val end: Int, val reach: Int)

    private class Candidate(val start: Int, val end: Int, val code: String, val gap: Int)

    fun parse(sender: String, body: String): Otp? {
        val text = normalize(body)
        val cues = findCues(text)
        if (cues.isEmpty()) return null
        val code = pickCode(text, cues) ?: return null
        return Otp(code = code, brand = brand(sender, text))
    }

    private fun normalize(body: String): String = body
        .replace(DASHES, "-")
        .replace(SPACES, " ")
        .trim()

    private fun findCues(text: String): List<Cue> {
        val strong = STRONG_CUES.flatMap { it.findAll(text) }
            .filterNot { NEGATED_BEFORE.containsMatchIn(text.take(it.range.first)) || NEGATED_AFTER.containsMatchIn(text.substring(it.range.last + 1)) }
            .map { Cue(it.range.first, it.range.last + 1, STRONG_REACH) }
        val weak = WEAK_CUES.flatMap { it.findAll(text) }
            .filterNot { NOT_A_CODE_WORDS.containsMatchIn(text.substring(maxOf(0, it.range.first - 30), it.range.first)) }
            .map { Cue(it.range.first, it.range.last + 1, WEAK_REACH) }
        return strong + weak
    }

    private fun pickCode(text: String, cues: List<Cue>): String? {
        val numbers = mutableListOf<Candidate>()
        val letterCodes = mutableListOf<Candidate>()
        for (match in CANDIDATE.findAll(text)) {
            val prefix = match.groups[1]
            val token = match.groupValues[2]
            val start = match.range.first
            val end = match.range.last + 1
            if (!looksLikeCode(text, start, end, token, prefix?.value)) continue
            val gap = cues.mapNotNull { cue ->
                val gap = when {
                    end <= cue.start -> cue.start - end
                    start >= cue.end -> start - cue.end
                    else -> 0
                }
                gap.takeIf { it <= cue.reach }
            }.minOrNull() ?: continue
            val candidate = Candidate(start, end, token, gap)
            if (token.any(Char::isLetter)) letterCodes += candidate else numbers += candidate
        }
        numbers.minByOrNull { it.gap }?.let { return it.code }
        if (PROMO.containsMatchIn(text)) return null
        return letterCodes.filter { it.gap <= LETTER_CODE_REACH }.minByOrNull { it.gap }?.code
    }

    private fun looksLikeCode(text: String, start: Int, end: Int, token: String, prefix: String?): Boolean {
        val before = text.substring(maxOf(0, start - 24), start)
        if (NOT_A_CODE_BEFORE.containsMatchIn(before)) return false
        // A prefix like "Ref-" or "TXN-" is the same as the word before it.
        if (prefix != null && NOT_A_CODE_BEFORE.containsMatchIn(prefix)) return false
        if (NOT_A_CODE_AFTER.containsMatchIn(text.substring(end))) return false
        if (YEAR.matches(token) && MONTH_BEFORE.containsMatchIn(before)) return false
        if (token.any(Char::isLetter) && NOT_A_LETTER_CODE.matches(token)) return false
        return true
    }

    // ── Brand ────────────────────────────────────────────────────────────────

    /** A capitalised word: "Swiggy", "HDFC", "PhonePe", "IndiGo". */
    private const val WORD = """(?<![\p{L}\p{N}])[A-Z][A-Za-z0-9&]+"""
    private const val TWO_WORDS = """($WORD)(?:\s+($WORD))?"""
    private const val CUE_WORDS =
        """otp|one[\s-]*time|verification|security|secret|login|log[\s-]?in|sign[\s-]?in|code|passcode|password|pin|auth\w*|confirmation"""

    /** In order of trust: the name right before the cue, a greeting, "log in to"/"verify", "for/at/on", the first word, a sign-off. */
    private val BRAND_PATTERNS = listOf(
        // "Your Amazon OTP", "HDFC Bank Credit Card OTP", "Microsoft account security code"
        Regex("""$TWO_WORDS(?:\s+(?i:bank|credit|debit|card|account|net\s*banking|netbanking|app))*\s+(?i:$CUE_WORDS)\b"""),
        // "Dear HDFC Bank Customer"
        Regex("""(?i:\bdear)\s+$TWO_WORDS\s+(?i:customer|user|member|card\s*holder|cardholder)\b"""),
        // "to log in to Zomato", "sign in to Myntra"
        Regex("""(?i:\b(?:log\s*-?\s*in|sign\s*-?\s*in)\s+(?:to|into|on)\s+(?:your\s+)?)$TWO_WORDS"""),
        // "to verify your Akasa Air account"
        Regex("""(?i:\bverify\s+(?:your\s+)?)$TWO_WORDS"""),
        // "for Swiggy", "at AMAZON", "on your Kotak Bank card"
        Regex("""(?i:\b(?:for|at|on)\s+(?:your\s+|the\s+)?)$TWO_WORDS"""),
        // "Swiggy: 1234 is your OTP", "[Zomato] …"
        Regex("""^(?:<#>\s*)?\[?$TWO_WORDS\]?\s*:"""),
        // "… -HDFC Bank", "- Team Paytm"
        Regex("""(?:^|[\s.!])(?:-|(?i:regards|thanks|thank\s+you),?)\s*$TWO_WORDS[\s.!]*$"""),
    )

    private val NOT_A_BRAND = setOf(
        "your", "you", "my", "our", "the", "this", "that", "its", "it", "is", "dear", "customer", "user", "member",
        "otp", "otps", "code", "one", "time", "password", "passcode", "pin", "verification", "verify", "security",
        "secret", "login", "log", "sign", "signin", "auth", "authentication", "confirmation", "transaction", "txn",
        "payment", "purchase", "order", "delivery", "online", "net", "netbanking", "internet", "mobile", "banking",
        "inr", "rs", "usd", "upi", "neft", "imps", "rtgs", "card", "credit", "debit", "account", "acct", "bank",
        "id", "sms", "valid", "validity", "do", "dont", "never", "please", "pls", "kindly", "use", "enter",
        "share", "not", "no", "all", "any", "anyone", "someone", "team", "regards", "thanks", "thank", "important",
        "alert", "note", "warning", "hi", "hello", "hey", "welcome", "new", "reset", "change", "registration",
        "register", "mins", "minutes", "min", "sec", "seconds", "hours", "hrs", "today", "tomorrow", "ist", "am",
        "pm", "app", "website", "web", "device", "phone", "number", "ref", "rrn", "utr", "for", "to", "at", "on",
        "in", "of", "and", "or", "with", "from", "by", "call", "dial", "block", "report", "fraud", "safe", "secure",
        "beware", "caution", "pan", "cvv", "atm", "emi", "kyc", "mandate", "autopay", "amount", "amt", "total",
        "balance", "bal", "limit", "rupees", "cash", "merchant", "shop", "store", "rider", "agent", "partner",
        "executive", "driver", "captain", "mon", "tue", "wed", "thu", "fri", "sat", "sun", "monday", "tuesday",
        "wednesday", "thursday", "friday", "saturday", "sunday", "jan", "feb", "mar", "apr", "may", "jun", "jul",
        "aug", "sep", "sept", "oct", "nov", "dec", "january", "february", "march", "april", "june", "july",
        "august", "september", "october", "november", "december", "ticket", "booking", "trip", "ride", "first",
        "last", "two", "step", "factor", "2fa", "e", "dob", "here", "click", "link", "tap", "if", "we", "they",
        "urgent", "confidential", "aapka", "apka", "aap", "tumhara", "kripya", "yeh", "ye", "hai", "ise",
    )

    /** Second words that only describe the brand's product: "Apple ID", "HDFC Bank". */
    private val GENERIC_SECOND = setOf("id", "bank", "account", "card", "app", "pay", "login", "ltd", "limited", "india")

    /**
     * A brand named in the text wins. A word we don't recognise only wins over
     * a sender header we don't know either; otherwise the header table decides.
     * From a phone number or short code, an unknown word is as likely a
     * person's name, so it shows no brand, unless the message is in SMS
     * Retriever form: no person types an app hash.
     */
    private fun brand(sender: String, text: String): String? {
        val fromText = brandInText(text)
        if (fromText != null && OtpBrands.known(fromText) != null) return OtpBrands.tidy(fromText)
        val fromSender = OtpBrands.fromSender(sender)
            ?: return fromText?.takeIf { isRetrieverMessage(text) }?.let(OtpBrands::tidy)
        if (OtpBrands.isKnownSender(sender)) return fromSender
        return fromText?.let(OtpBrands::tidy) ?: fromSender
    }

    /** "<#>" up front, or the 11-character app hash at the end ("… PB4eZdEbMPO"). */
    private val RETRIEVER_HASH = Regex("""(?:^|\s)(?=\S*\d)(?=\S*[a-z])(?=\S*[A-Z])[A-Za-z0-9+/]{11}$""")

    private fun isRetrieverMessage(text: String): Boolean = text.startsWith("<#>") || RETRIEVER_HASH.containsMatchIn(text)

    private fun brandInText(text: String): String? {
        for (pattern in BRAND_PATTERNS) {
            for (match in pattern.findAll(text)) {
                val words = listOfNotNull(match.groups[1]?.value, match.groups[2]?.value)
                    .dropWhile { it.lowercase() in NOT_A_BRAND }
                pickName(words)?.let { return it }
            }
        }
        return null
    }

    private fun pickName(words: List<String>): String? {
        val first = words.firstOrNull() ?: return null
        if (first.lowercase() in NOT_A_BRAND || first.none(Char::isLetter)) return null
        val second = words.getOrNull(1)?.takeUnless { it.lowercase() in NOT_A_BRAND }
            ?: return first
        val pair = "$first $second"
        return when {
            OtpBrands.known(pair) != null -> pair
            OtpBrands.known(first) != null -> first
            second.lowercase() in GENERIC_SECOND -> first
            pair.length <= 12 -> pair
            else -> first
        }
    }
}
