package com.vkpdeveloper.ftw.finance

import java.util.Locale

/** What a bank debit message says, before it becomes a pending spend. */
data class DebitParts(
    val amount: Double,
    val bank: String,
    val accountLast4: String,
    val merchant: String,
    val reference: String,
)

/**
 * Debit messages from banks the dedicated parsers don't know (N84). Plain
 * rules: a debit word, an amount in rupees, and nothing that says it's a
 * credit, a code, a bill or a request. The merchant is cleaned so the
 * spend pop-up's remembered category matches next time.
 */
object GenericBankSms {
    private val AMOUNT = Regex("""(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val DEBIT = Regex("""\b(debited|spent|paid|sent|withdrawn|purchase|charged|txn of|transaction of)\b""", RegexOption.IGNORE_CASE)
    private val NOT_A_SPEND = Regex(
        """\b(otp|one time password|will be debited|is due|due date|due on|due by|collect request|requested|mandate|autopay set|declined|failed|reversed|refund|refunded|cashback|statement|minimum due)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val CREDIT = Regex("""\b(credited|received)\b""", RegexOption.IGNORE_CASE)
    private val ACCOUNT = Regex(
        """(?:a/c|acct|account|card)\s*(?:no\.?\s*)?(?:ending\s*(?:with\s*|in\s*)?)?[x*]*\s*(\d{3,4})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val REFERENCE = Regex("""(?:ref(?:erence)?\.?\s*(?:no\.?)?|utr|rrn|txn\s*id)\s*[:#.]?\s*(\w{6,})""", RegexOption.IGNORE_CASE)
    private val UPI_PATH = Regex("""UPI/(?:P2[AM]|DR|CR)/\d+/([^/\n]+)""", RegexOption.IGNORE_CASE)
    private val VPA = Regex("""\b(?:vpa\s+|to\s+)?([\w.-]{2,})@[a-z]{2,}""", RegexOption.IGNORE_CASE)
    private val TO_AT = Regex(
        """\b(?:to|at|towards|info:?)\s+([A-Za-z][\w&*' .-]{1,40}?)(?=\s+(?:on|via|ref|upi|avl|avail|bal|from|using|for)\b|[.,;\n]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val BANKS = listOf(
        "SBI", "ICICI", "Kotak", "Axis", "HDFC", "Yes Bank", "IDFC", "PNB", "Bank of Baroda", "Canara",
        "IndusInd", "Federal", "RBL", "Citi", "HSBC", "Standard Chartered", "AU Bank", "Union Bank", "IDBI",
    )

    fun parse(message: String): DebitParts? {
        if (NOT_A_SPEND.containsMatchIn(message)) return null
        val debit = DEBIT.find(message) ?: return null
        // "credited to VPA ..." inside a debit message is fine; a message that opens with a credit is not a spend.
        CREDIT.find(message)?.let { if (it.range.first < debit.range.first) return null }
        val amount = AMOUNT.find(message)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        return DebitParts(
            amount = amount,
            bank = BANKS.firstOrNull { Regex("""\b${Regex.escape(it)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(message) }
                ?.uppercase(Locale.US) ?: "BANK",
            accountLast4 = ACCOUNT.find(message)?.groupValues?.get(1).orEmpty(),
            merchant = merchant(message),
            reference = REFERENCE.find(message)?.groupValues?.get(1).orEmpty(),
        )
    }

    fun merchant(message: String): String {
        val raw = UPI_PATH.find(message)?.groupValues?.get(1)
            ?: VPA.find(message)?.groupValues?.get(1)
            ?: TO_AT.find(message)?.groupValues?.get(1)
            ?: return ""
        return MerchantNames.clean(raw)
    }
}

/** "PAYTM*1234", "swiggy.food" and "AMAZON PAY INDIA PVT LTD" become Paytm, Swiggy and Amazon Pay. */
object MerchantNames {
    private val KNOWN = listOf(
        "swiggy" to "Swiggy", "zomato" to "Zomato", "blinkit" to "Blinkit", "zepto" to "Zepto", "bigbasket" to "BigBasket",
        "amazon pay" to "Amazon Pay", "amazon" to "Amazon", "flipkart" to "Flipkart", "myntra" to "Myntra",
        "uber" to "Uber", "ola" to "Ola", "rapido" to "Rapido", "irctc" to "IRCTC", "makemytrip" to "MakeMyTrip",
        "netflix" to "Netflix", "spotify" to "Spotify", "hotstar" to "Hotstar", "youtube" to "YouTube", "google" to "Google",
        "apple" to "Apple", "jio" to "Jio", "airtel" to "Airtel", "paytm" to "Paytm", "phonepe" to "PhonePe",
        "starbucks" to "Starbucks", "dominos" to "Domino's", "mcdonald" to "McDonald's", "dmart" to "DMart",
    )
    private val NOISE = Regex("""\b(pvt|private|ltd|limited|india|payments?|technologies|services|retail|online|com|www)\b""", RegexOption.IGNORE_CASE)

    fun clean(raw: String): String {
        val base = raw.substringBefore('@').substringBefore('*').replace(Regex("""[._\-/]+"""), " ").replace(Regex("""\d{3,}"""), " ")
        val lower = base.lowercase(Locale.US)
        KNOWN.firstOrNull { (key, _) -> Regex("""\b${key}s?\b""").containsMatchIn(lower) }?.let { return it.second }
        val words = NOISE.replace(base, " ").trim().split(Regex("""\s+""")).filter { it.isNotBlank() }.take(4)
        return words.joinToString(" ") { word ->
            word.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
        }
    }
}
