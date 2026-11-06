package com.vkpdeveloper.ftw.notifications

/**
 * "Is this a scam?" (N25), rules only, on the phone. A message from someone
 * who isn't a saved contact (a raw number or a sender header) that also asks
 * for a call to a mobile number, carries a shortened or lookalike link, or
 * pushes a KYC, cut-off, block or prize story. Worded as "looks like": it
 * labels, it never blocks or hides.
 */
object ScamCheck {
    /** "asks you to call an unknown number", or null when nothing looks off. */
    fun reason(sender: String, text: String): String? {
        if (!unknownSender(sender.trim())) return null
        val said = text.lowercase()
        return when {
            SHORT_LINK.containsMatchIn(said) -> "has a shortened link"
            LOOKALIKE.containsMatchIn(said) -> "the link is not the real site"
            CALL_WORDS.containsMatchIn(said) && MOBILE.containsMatchIn(text) -> "asks you to call an unknown number"
            PRESSURE.containsMatchIn(said) && (LINK.containsMatchIn(said) || MOBILE.containsMatchIn(text)) -> "pushes you to act through a link or number"
            PRIZE.containsMatchIn(said) -> "promises money you didn't expect"
            else -> null
        }
    }

    fun line(sender: String, text: String): String? = reason(sender, text)?.let { "Looks like a scam: $it" }

    /** Not a saved contact: the SMS app shows a raw number or a sender header like "VM-PWRSUP". */
    private fun unknownSender(sender: String): Boolean =
        sender.isEmpty() || NUMBER.matches(sender) || HEADER.matches(sender)

    private val NUMBER = Regex("[+()\\d\\s-]{5,}")
    private val HEADER = Regex("[A-Z]{2}-[A-Z0-9]{5,9}(-[A-Z])?")
    private val MOBILE = Regex("(?<!\\d)(\\+?91[\\s-]?)?[6-9]\\d{4}[\\s-]?\\d{5}(?!\\d)")
    private val CALL_WORDS = Regex("\\b(call|contact|whatsapp|dial|reach)\\b")
    private val SHORT_LINK = Regex("\\b(bit\\.ly|tinyurl\\.com|t\\.co|is\\.gd|cutt\\.ly|rb\\.gy|shorturl\\.at|tiny\\.cc|ow\\.ly)/")
    private val LOOKALIKE = Regex("\\b[a-z0-9-]*(sbi|hdfc|icici|axis|paytm|amazon|flipkart|bescom|indiapost|kyc)[a-z0-9-]*-[a-z0-9-]+\\.(in|com|net|xyz|top|info|online|site)\\b")
    private val LINK = Regex("(https?://|www\\.|\\.[a-z]{2,6}/)")
    private val PRESSURE = Regex("\\b(kyc|pan (card )?(update|link)|account (will be |is )?(blocked|suspended|deactivated)|electricity (will be |connection )?(cut|disconnect)|power (will be )?cut|bill (is )?(pending|overdue)|parcel (is )?(on hold|held|returned)|refund|reward points? (expir|redeem))")
    private val PRIZE = Regex("\\b(you have won|you've won|lottery|lucky draw|claim your (prize|reward|cash))\\b")
}
