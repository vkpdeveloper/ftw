package com.vkpdeveloper.ftw.otp

/** Short brand names for the senders of one-time codes, kept to a word where possible. */
object OtpBrands {
    private const val MAX_LENGTH = 12

    /** The middle part of common Indian DLT headers ("AD-HDFCBK-T") to the brand people know. */
    private val HEADERS = mapOf(
        "HDFCBK" to "HDFC",
        "ICICIB" to "ICICI",
        "ICICIT" to "ICICI",
        "SBIINB" to "SBI",
        "SBIOTP" to "SBI",
        "SBIUPI" to "SBI",
        "CBSSBI" to "SBI",
        "ATMSBI" to "SBI",
        "SBICRD" to "SBI",
        "AXISBK" to "Axis",
        "KOTAKB" to "Kotak",
        "YESBNK" to "Yes Bank",
        "IDFCFB" to "IDFC",
        "INDUSB" to "IndusInd",
        "PNBSMS" to "PNB",
        "BOBTXN" to "BOB",
        "BOBSMS" to "BOB",
        "CANBNK" to "Canara",
        "UNIONB" to "Union Bank",
        "FEDBNK" to "Federal",
        "RBLBNK" to "RBL",
        "AUBANK" to "AU Bank",
        "AMEXIN" to "Amex",
        "PAYTM" to "Paytm",
        "IPAYTM" to "Paytm",
        "PHONPE" to "PhonePe",
        "GPAY" to "GPay",
        "MOBIKW" to "MobiKwik",
        "CREDIN" to "CRED",
        "SWIGGY" to "Swiggy",
        "ZOMATO" to "Zomato",
        "AMAZON" to "Amazon",
        "AMZNIN" to "Amazon",
        "FLPKRT" to "Flipkart",
        "MYNTRA" to "Myntra",
        "AJIOIN" to "AJIO",
        "NYKAA" to "Nykaa",
        "MEESHO" to "Meesho",
        "BLNKIT" to "Blinkit",
        "ZEPTON" to "Zepto",
        "BIGBSK" to "BigBasket",
        "IRCTC" to "IRCTC",
        "UBER" to "Uber",
        "UBERIN" to "Uber",
        "OLACAB" to "Ola",
        "RAPIDO" to "Rapido",
        "MMTRIP" to "MakeMyTrip",
        "INDIGO" to "IndiGo",
        "AIRIND" to "Air India",
        "AIRTEL" to "Airtel",
        "JIOINF" to "Jio",
        "UIDAI" to "Aadhaar",
        "EPFOHO" to "EPFO",
        "ZERODH" to "Zerodha",
        "GROWWI" to "Groww",
        "UPSTOX" to "Upstox",
        "GOOGLE" to "Google",
        "BKMSHW" to "BookMyShow",
        "NETFLX" to "Netflix",
        "LNKDIN" to "LinkedIn",
    )

    /** Names as they appear in message text, lowercased, to how they show on home. */
    private val NAMES: Map<String, String> = HEADERS.values.associateBy { it.lowercase() } + mapOf(
        "hdfc bank" to "HDFC",
        "icici bank" to "ICICI",
        "axis bank" to "Axis",
        "kotak bank" to "Kotak",
        "kotak mahindra" to "Kotak",
        "state bank" to "SBI",
        "sbi card" to "SBI",
        "yes bank" to "Yes Bank",
        "union bank" to "Union Bank",
        "federal bank" to "Federal",
        "canara bank" to "Canara",
        "indusind bank" to "IndusInd",
        "google pay" to "GPay",
        "amazon pay" to "Amazon",
        "apple" to "Apple",
        "apple id" to "Apple",
        "microsoft" to "Microsoft",
        "whatsapp" to "WhatsApp",
        "telegram" to "Telegram",
        "instagram" to "Instagram",
        "facebook" to "Facebook",
        "snapchat" to "Snapchat",
        "discord" to "Discord",
        "air india" to "Air India",
        "vistara" to "Vistara",
        "akasa" to "Akasa",
        "spicejet" to "SpiceJet",
        "dunzo" to "Dunzo",
        "big basket" to "BigBasket",
        "cleartrip" to "Cleartrip",
        "goibibo" to "Goibibo",
        "jio" to "Jio",
    )

    /** The brand a known name in message text stands for, or null when it isn't one we know. */
    fun known(name: String): String? = NAMES[name.lowercase()]

    /**
     * The brand behind an SMS sender. A known DLT header maps through the table;
     * an unknown one shows its header code in title case. Phone numbers and
     * short codes have no brand.
     */
    fun fromSender(sender: String): String? {
        val code = headerCode(sender) ?: return null
        return HEADERS[code] ?: code.lowercase().replaceFirstChar { it.uppercase() }.take(MAX_LENGTH)
    }

    /** True when the header is in the table, so it beats a word in the text we don't recognise. */
    fun isKnownSender(sender: String): Boolean = headerCode(sender)?.let(HEADERS::containsKey) == true

    /** "AD-HDFCBK-T" → "HDFCBK". The 2-letter route prefix and 1-letter type suffix are dropped. */
    private fun headerCode(sender: String): String? =
        sender.trim().uppercase().split('-')
            .firstOrNull { part -> part.length >= 3 && part.all { it.isLetterOrDigit() } && part.any { it.isLetter() } }

    /** Fits a brand found in the text: known names in their usual case, shouted ones calmed, capped in length. */
    fun tidy(name: String): String {
        known(name)?.let { return it }
        val calm = if (name.length > 4 && name.all { it.isUpperCase() || !it.isLetter() }) {
            name.lowercase().replaceFirstChar { it.uppercase() }
        } else {
            name
        }
        return calm.take(MAX_LENGTH)
    }
}
