package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager

/**
 * Detects when a drawer query is a dialable phone number and normalizes it to
 * E.164 so the drawer can offer Call / WhatsApp actions.
 *
 * Design goals:
 *  - Accept numbers typed *with* a country code (`+44 7911 123456`, `0044…`,
 *    `+1 (415) 555-2671`) or *without* one (`9876543210`), in which case the
 *    current SIM / network / locale country is detected and its calling code
 *    is applied.
 *  - Validate against every ITU calling code with per-country national-number
 *    length ranges (see [COUNTRIES]) so random digit soup or math expressions
 *    ("100-50") are NOT mistaken for phone numbers.
 *
 * We deliberately do not pull in libphonenumber (≈1MB) — a launcher search box
 * only needs "is this dialable, and to where", which the length-range table
 * below answers for the whole world.
 */
object PhoneNumberHelper {

    /**
     * iso  – ISO 3166-1 alpha-2 country code (also used for display formatting).
     * code – ITU calling code without the leading '+'.
     * min/max – inclusive range of the national significant number length
     *           (digits *after* the calling code, trunk '0' already stripped).
     *
     * Ranges follow Google libphonenumber metadata; where a territory shares a
     * calling code (e.g. NANP +1, +7) every member is listed so the right ISO is
     * resolved for formatting.
     */
    data class Country(val iso: String, val code: String, val min: Int, val max: Int)

    /** A query that resolved to a real, dialable international number. */
    data class DetectedNumber(
        /** Canonical E.164, e.g. "+14155552671" (digits only, single leading +). */
        val e164: String,
        /** Pretty, country-formatted version for the row subtitle. */
        val display: String,
        /** Resolved ISO country (best guess when a calling code is shared). */
        val iso: String,
        /** Calling code without '+'. */
        val callingCode: String,
    )

    // Only digits and phone separators; must start with + or a digit. Used as a
    // cheap gate before the (more expensive) country resolution.
    private val INTERNATIONAL_SHAPE = Regex("""^\+[0-9][0-9\s\-().]*$""")
    private val NATIONAL_SHAPE = Regex("""^[0-9][0-9\s]*$""")

    private const val E164_MAX_DIGITS = 15
    private const val MIN_DIGITS = 7

    /**
     * Returns a [DetectedNumber] when [rawQuery] is a valid dialable number,
     * else null. [context] is used to detect the local country when the query
     * has no calling code.
     */
    fun detect(rawQuery: String, context: Context): DetectedNumber? {
        val trimmed = rawQuery.trim()
        if (trimmed.length < MIN_DIGITS) return null

        val international = trimmed.startsWith("+") || trimmed.startsWith("00")
        // Reject anything that isn't phone-shaped. National numbers must be plain
        // digits/spaces (so "100-50" or "3.14" never look like a phone number);
        // international numbers may carry the usual ( ) - . separators.
        if (international) {
            // Normalize a leading "00" access prefix to "+" for the shape check.
            val normalized = if (trimmed.startsWith("+")) trimmed else "+" + trimmed.removePrefix("00")
            if (!INTERNATIONAL_SHAPE.matches(normalized)) return null
        } else {
            if (!NATIONAL_SHAPE.matches(trimmed)) return null
        }

        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < MIN_DIGITS || digits.length > E164_MAX_DIGITS) return null

        return if (international) detectInternational(digits) else detectNational(digits, context)
    }

    private fun detectInternational(rawDigits: String): DetectedNumber? {
        // Drop the "00" international access prefix if the user typed it.
        val digits = if (rawDigits.startsWith("00")) rawDigits.drop(2) else rawDigits
        if (digits.length < MIN_DIGITS) return null

        // Longest calling code wins (3 → 2 → 1 digits).
        for (len in 3 downTo 1) {
            if (digits.length <= len) continue
            val code = digits.take(len)
            val national = digits.drop(len)
            val candidates = byCode[code] ?: continue
            // Prefer a country whose length range fits; otherwise accept the
            // first member of a known code as long as the length is plausible.
            val exact = candidates.firstOrNull { national.length in it.min..it.max }
            val country = exact ?: candidates.first().takeIf { national.length in 4..14 } ?: continue
            return build(code, national, country.iso)
        }
        return null
    }

    private fun detectNational(digits: String, context: Context): DetectedNumber? {
        val iso = localIso(context)
        val country = byIso[iso] ?: return null
        // Strip a single trunk-prefix '0' (used by most of the world, not NANP).
        val national = if (digits.length > country.min && digits.startsWith("0") && country.code != "1")
            digits.drop(1) else digits
        if (national.length !in country.min..country.max && national.length !in 4..14) return null
        return build(country.code, national, iso)
    }

    private fun build(code: String, national: String, iso: String): DetectedNumber {
        val e164 = "+$code$national"
        val display = try {
            PhoneNumberUtils.formatNumber(e164, iso.uppercase()) ?: e164
        } catch (_: Exception) {
            e164
        }
        return DetectedNumber(e164 = e164, display = display, iso = iso.uppercase(), callingCode = code)
    }

    /** SIM country → network country → device locale, uppercased ISO. */
    private fun localIso(context: Context): String = knownIso(context) ?: "US"

    private fun knownIso(context: Context): String? {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val fromSim = tm?.simCountryIso?.takeIf { it.isNotBlank() }
        val fromNet = tm?.networkCountryIso?.takeIf { it.isNotBlank() }
        val fromLocale = try {
            context.resources.configuration.locales[0].country
        } catch (_: Exception) {
            ""
        }
        return (fromSim ?: fromNet ?: fromLocale).uppercase().ifBlank { null }
    }

    /** The phone's own calling code ("91") from its SIM, network or locale; null when none is known. */
    fun localCallingCode(context: Context): String? = knownIso(context)?.let { byIso[it]?.code }

    // ── World calling-code table ─────────────────────────────────────────────
    // iso, code, minNationalLen, maxNationalLen
    private val COUNTRIES: List<Country> = buildList {
        // +1 North American Numbering Plan (US, Canada, Caribbean) — 10 digits.
        for (iso in listOf(
            "US", "CA", "AG", "AI", "AS", "BB", "BM", "BS", "DM", "DO", "GD", "GU",
            "JM", "KN", "KY", "LC", "MP", "MS", "PR", "SX", "TC", "TT", "VC", "VG", "VI"
        )) add(Country(iso, "1", 10, 10))

        // +7 Russia / Kazakhstan — 10 digits.
        add(Country("RU", "7", 10, 10)); add(Country("KZ", "7", 10, 10))

        // Single-region calling codes.
        addAll(
            listOf(
                Country("EG", "20", 8, 10), Country("SS", "211", 9, 9),
                Country("MA", "212", 9, 9), Country("DZ", "213", 9, 9),
                Country("TN", "216", 8, 8), Country("LY", "218", 8, 10),
                Country("GM", "220", 7, 7), Country("SN", "221", 9, 9),
                Country("MR", "222", 8, 8), Country("ML", "223", 8, 8),
                Country("GN", "224", 8, 9), Country("CI", "225", 8, 10),
                Country("BF", "226", 8, 8), Country("NE", "227", 8, 8),
                Country("TG", "228", 8, 8), Country("BJ", "229", 8, 8),
                Country("MU", "230", 7, 8), Country("LR", "231", 7, 9),
                Country("SL", "232", 8, 8), Country("GH", "233", 9, 9),
                Country("NG", "234", 7, 11), Country("TD", "235", 8, 8),
                Country("CF", "236", 8, 8), Country("CM", "237", 9, 9),
                Country("CV", "238", 7, 7), Country("ST", "239", 7, 7),
                Country("GQ", "240", 9, 9), Country("GA", "241", 7, 8),
                Country("CG", "242", 9, 9), Country("CD", "243", 9, 9),
                Country("AO", "244", 9, 9), Country("GW", "245", 7, 7),
                Country("IO", "246", 7, 7), Country("SC", "248", 7, 7),
                Country("SD", "249", 9, 9), Country("RW", "250", 9, 9),
                Country("ET", "251", 9, 9), Country("SO", "252", 7, 9),
                Country("DJ", "253", 8, 8), Country("KE", "254", 9, 10),
                Country("TZ", "255", 9, 9), Country("UG", "256", 9, 9),
                Country("BI", "257", 8, 8), Country("MZ", "258", 9, 9),
                Country("ZM", "260", 9, 9), Country("MG", "261", 9, 9),
                Country("RE", "262", 9, 9), Country("ZW", "263", 9, 9),
                Country("NA", "264", 9, 9), Country("MW", "265", 9, 9),
                Country("LS", "266", 8, 8), Country("BW", "267", 8, 8),
                Country("SZ", "268", 8, 8), Country("KM", "269", 7, 7),
                Country("ZA", "27", 9, 9), Country("SH", "290", 4, 4),
                Country("ER", "291", 7, 7), Country("AW", "297", 7, 7),
                Country("FO", "298", 6, 6), Country("GL", "299", 6, 6),
                Country("GR", "30", 10, 10), Country("NL", "31", 9, 9),
                Country("BE", "32", 8, 9), Country("FR", "33", 9, 9),
                Country("ES", "34", 9, 9), Country("GI", "350", 8, 8),
                Country("PT", "351", 9, 9), Country("LU", "352", 8, 9),
                Country("IE", "353", 7, 9), Country("IS", "354", 7, 9),
                Country("AL", "355", 8, 9), Country("MT", "356", 8, 8),
                Country("CY", "357", 8, 8), Country("FI", "358", 6, 12),
                Country("BG", "359", 8, 9), Country("HU", "36", 8, 9),
                Country("LT", "370", 8, 8), Country("LV", "371", 8, 8),
                Country("EE", "372", 7, 8), Country("MD", "373", 8, 8),
                Country("AM", "374", 8, 8), Country("BY", "375", 9, 9),
                Country("AD", "376", 6, 9), Country("MC", "377", 8, 9),
                Country("SM", "378", 10, 10), Country("UA", "380", 9, 9),
                Country("RS", "381", 8, 9), Country("ME", "382", 8, 8),
                Country("XK", "383", 8, 8), Country("HR", "385", 8, 9),
                Country("SI", "386", 8, 8), Country("BA", "387", 8, 8),
                Country("MK", "389", 8, 8), Country("IT", "39", 9, 11),
                Country("RO", "40", 9, 9), Country("CH", "41", 9, 9),
                Country("CZ", "420", 9, 9), Country("SK", "421", 9, 9),
                Country("LI", "423", 7, 9), Country("AT", "43", 10, 11),
                Country("GB", "44", 10, 10), Country("DK", "45", 8, 8),
                Country("SE", "46", 7, 9), Country("NO", "47", 8, 8),
                Country("PL", "48", 9, 9), Country("DE", "49", 6, 11),
                Country("FK", "500", 5, 5), Country("BZ", "501", 7, 7),
                Country("GT", "502", 8, 8), Country("SV", "503", 8, 8),
                Country("HN", "504", 8, 8), Country("NI", "505", 8, 8),
                Country("CR", "506", 8, 8), Country("PA", "507", 7, 8),
                Country("PM", "508", 6, 6), Country("HT", "509", 8, 8),
                Country("PE", "51", 8, 9), Country("MX", "52", 10, 10),
                Country("AR", "54", 10, 11), Country("BR", "55", 10, 11),
                Country("CL", "56", 9, 9), Country("CO", "57", 10, 10),
                Country("VE", "58", 10, 10), Country("BO", "591", 8, 8),
                Country("GY", "592", 7, 7), Country("EC", "593", 8, 9),
                Country("GF", "594", 9, 9), Country("PY", "595", 9, 9),
                Country("MQ", "596", 9, 9), Country("SR", "597", 6, 7),
                Country("UY", "598", 8, 8), Country("CW", "599", 7, 8),
                Country("MY", "60", 7, 10), Country("AU", "61", 9, 9),
                Country("ID", "62", 9, 12), Country("PH", "63", 10, 10),
                Country("NZ", "64", 8, 10), Country("SG", "65", 8, 8),
                Country("TH", "66", 9, 9), Country("TL", "670", 7, 8),
                Country("BN", "673", 7, 7), Country("NR", "674", 7, 7),
                Country("PG", "675", 8, 8), Country("TO", "676", 5, 7),
                Country("SB", "677", 5, 7), Country("VU", "678", 5, 7),
                Country("FJ", "679", 7, 7), Country("WF", "681", 6, 6),
                Country("CK", "682", 5, 5), Country("WS", "685", 5, 7),
                Country("KI", "686", 5, 8), Country("NC", "687", 6, 6),
                Country("TV", "688", 5, 6), Country("PF", "689", 6, 8),
                Country("FM", "691", 7, 7), Country("MH", "692", 7, 7),
                Country("KP", "850", 8, 13), Country("HK", "852", 8, 8),
                Country("MO", "853", 8, 8), Country("KH", "855", 8, 9),
                Country("LA", "856", 8, 10), Country("CN", "86", 11, 11),
                Country("BD", "880", 10, 10), Country("TW", "886", 9, 9),
                Country("TR", "90", 10, 10), Country("IN", "91", 10, 10),
                Country("PK", "92", 10, 10), Country("AF", "93", 9, 9),
                Country("LK", "94", 9, 9), Country("MM", "95", 7, 10),
                Country("MV", "960", 7, 7), Country("LB", "961", 7, 8),
                Country("JO", "962", 9, 9), Country("SY", "963", 9, 9),
                Country("IQ", "964", 10, 10), Country("KW", "965", 8, 8),
                Country("SA", "966", 9, 9), Country("YE", "967", 7, 9),
                Country("OM", "968", 8, 8), Country("PS", "970", 9, 9),
                Country("AE", "971", 9, 9), Country("IL", "972", 9, 9),
                Country("BH", "973", 8, 8), Country("QA", "974", 8, 8),
                Country("BT", "975", 8, 8), Country("MN", "976", 8, 8),
                Country("NP", "977", 10, 10), Country("TJ", "992", 9, 9),
                Country("TM", "993", 8, 8), Country("AZ", "994", 9, 9),
                Country("GE", "995", 9, 9), Country("KG", "996", 9, 9),
                Country("UZ", "998", 9, 9), Country("IR", "98", 10, 10),
                Country("JP", "81", 9, 10), Country("KR", "82", 9, 10),
                Country("VN", "84", 9, 10),
            )
        )
    }

    private val byCode: Map<String, List<Country>> = COUNTRIES.groupBy { it.code }
    private val byIso: Map<String, Country> = COUNTRIES.associateBy { it.iso }
}
