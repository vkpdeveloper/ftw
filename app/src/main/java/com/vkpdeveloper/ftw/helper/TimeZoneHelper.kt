package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.data.SearchResult
import java.util.TimeZone

object TimeZoneHelper {
    private val whitespaceRegex = Regex("\\s+")
    // TIME TZ1 to/in TZ2 (explicit source + target)
    private val p3 = Regex("""^(\d{1,4}(?::\d{2})?)\s*([a-z_]+)\s+(?:to|in)\s+([a-z_]+)$""")
    // TIME TZ1 TZ2 (no keyword, space-separated)
    private val p3b = Regex("""^(\d{1,4}(?::\d{2})?)\s+([a-z_]+)\s+([a-z_]+)$""")
    // TIME in TZ or TIME TZ (local → target)
    private val p2 = Regex("""^(\d{1,4}(?::\d{2})?)(?:\s+in)?\s+([a-z_]+)$""")

    // UTC offsets in minutes for all major timezone abbreviations
    private val tzOffsets = mapOf(
        // UTC / GMT
        "UTC" to 0, "GMT" to 0, "Z" to 0, "UT" to 0,
        // North America
        "NST" to -210, "NDT" to -150,   // Newfoundland       −3:30 / −2:30
        "AST" to -240, "ADT" to -180,   // Atlantic           −4:00 / −3:00
        "EST" to -300, "EDT" to -240,   // Eastern            −5:00 / −4:00
        "CST" to -360, "CDT" to -300,   // Central (NA)       −6:00 / −5:00
        "MST" to -420, "MDT" to -360,   // Mountain           −7:00 / −6:00
        "PST" to -480, "PDT" to -420,   // Pacific            −8:00 / −7:00
        "AKST" to -540, "AKDT" to -480, // Alaska             −9:00 / −8:00
        "HST" to -600, "HDT" to -540,   // Hawaii            −10:00 / −9:00
        "SST" to -660,                  // Samoa             −11:00
        "CHST" to 600,                  // Chamorro (Guam)   +10:00
        // South America
        "BRT" to -180, "BRST" to -120,  // Brazil             −3:00 / −2:00
        "ART" to -180,                  // Argentina          −3:00
        "UYT" to -180,                  // Uruguay            −3:00
        "SRT" to -180,                  // Suriname           −3:00
        "PYT" to -240, "PYST" to -180,  // Paraguay           −4:00 / −3:00
        "BOT" to -240,                  // Bolivia            −4:00
        "CLT" to -240, "CLST" to -180,  // Chile              −4:00 / −3:00
        "GYT" to -240,                  // Guyana             −4:00
        "VET" to -270,                  // Venezuela          −4:30
        "ECT" to -300,                  // Ecuador            −5:00
        "COT" to -300,                  // Colombia           −5:00
        "PET" to -300,                  // Peru               −5:00
        // Europe
        "WET" to 0, "WEST" to 60,       // W. Europe          +0:00 / +1:00
        "BST" to 60,                    // British Summer     +1:00
        "ISH" to 60,                    // Irish Standard     +1:00
        "CET" to 60, "CEST" to 120,     // Central Europe     +1:00 / +2:00
        "EET" to 120, "EEST" to 180,    // Eastern Europe     +2:00 / +3:00
        "FET" to 180,                   // Further-Eastern EU +3:00
        "MSK" to 180, "MSD" to 240,     // Moscow             +3:00 / +4:00
        "TRT" to 180,                   // Turkey             +3:00
        "SAMT" to 240,                  // Samara             +4:00
        "YEKT" to 300,                  // Yekaterinburg      +5:00
        "OMST" to 360,                  // Omsk               +6:00
        "NOVT" to 420,                  // Novosibirsk        +7:00
        "KRAT" to 480,                  // Krasnoyarsk        +8:00 (note: was 420 pre-2014)
        "IRKT" to 480,                  // Irkutsk            +8:00
        "YAKT" to 540,                  // Yakutsk            +9:00
        "VLAT" to 600,                  // Vladivostok       +10:00
        "MAGT" to 660,                  // Magadan           +11:00
        "PETT" to 720,                  // Kamchatka         +12:00
        // Africa
        "CVT" to -60,                   // Cape Verde         −1:00
        "WAT" to 60,                    // West Africa        +1:00
        "WAST" to 120,                  // West Africa Summer +2:00
        "CAT" to 120,                   // Central Africa     +2:00
        "SAST" to 120,                  // South Africa       +2:00
        "EAT" to 180,                   // East Africa        +3:00
        // Middle East
        "IRST" to 210,                  // Iran Standard      +3:30
        "IRDT" to 270,                  // Iran Daylight      +4:30
        "GST" to 240,                   // Gulf Standard      +4:00
        "AMT" to 240,                   // Armenia            +4:00
        "AZT" to 240,                   // Azerbaijan         +4:00
        "GET" to 240,                   // Georgia            +4:00
        "MUT" to 240,                   // Mauritius          +4:00
        "RET" to 240,                   // Réunion            +4:00
        "SCT" to 240,                   // Seychelles         +4:00
        "AFT" to 270,                   // Afghanistan        +4:30
        // Asia
        "PKT" to 300,                   // Pakistan           +5:00
        "UZT" to 300,                   // Uzbekistan         +5:00
        "TJT" to 300,                   // Tajikistan         +5:00
        "TMT" to 300,                   // Turkmenistan       +5:00
        "ORAT" to 300,                  // Oral               +5:00
        "IST" to 330,                   // India Standard     +5:30
        "SLT" to 330,                   // Sri Lanka          +5:30
        "NPT" to 345,                   // Nepal              +5:45
        "BDT" to 360,                   // Bangladesh         +6:00
        "BST_BD" to 360,                // Bangladesh (alt)   +6:00
        "BTT" to 360,                   // Bhutan             +6:00
        "ALMT" to 360,                  // Almaty             +6:00
        "QYZT" to 360,                  // Qyzylorda          +6:00
        "MMT" to 390,                   // Myanmar            +6:30
        "CCT" to 390,                   // Cocos Islands      +6:30
        "ICT" to 420,                   // Indochina          +7:00
        "WIB" to 420,                   // Western Indonesia  +7:00
        "HOVT" to 420,                  // Hovd               +7:00
        "THA" to 420,                   // Thailand           +7:00
        "CST_CN" to 480,                // China Standard     +8:00
        "AWST" to 480,                  // Australian Western +8:00
        "HKT" to 480,                   // Hong Kong          +8:00
        "SGT" to 480,                   // Singapore          +8:00
        "MYT" to 480,                   // Malaysia           +8:00
        "PHT" to 480,                   // Philippines        +8:00
        "BNT" to 480,                   // Brunei             +8:00
        "WITA" to 480,                  // Central Indonesia  +8:00
        "TWT" to 480,                   // Taiwan             +8:00
        "ULAT" to 480,                  // Ulaanbaatar        +8:00
        "AWDT" to 540,                  // Australian W. Day  +9:00
        "JST" to 540,                   // Japan Standard     +9:00
        "KST" to 540,                   // Korea Standard     +9:00
        "WIT" to 540,                   // Eastern Indonesia  +9:00
        "TLT" to 540,                   // East Timor         +9:00
        "PWT" to 540,                   // Palau              +9:00
        "ACST" to 570,                  // Australian Central +9:30
        "ACDT" to 630,                  // Aust. Central Day +10:30
        "AEST" to 600,                  // Australian Eastern+10:00
        "PGT" to 600,                   // Papua New Guinea  +10:00
        "CHUT" to 600,                  // Chuuk             +10:00
        "AEDT" to 660,                  // Aust. Eastern Day +11:00
        "PONT" to 660,                  // Pohnpei           +11:00
        "SBT" to 660,                   // Solomon Islands   +11:00
        "VUT" to 660,                   // Vanuatu           +11:00
        "NCT" to 660,                   // New Caledonia     +11:00
        "NFT" to 660,                   // Norfolk Island    +11:00
        "NZST" to 720,                  // New Zealand       +12:00
        "NZDT" to 780,                  // New Zealand Day.  +13:00
        "FJT" to 720,                   // Fiji              +12:00
        "TVT" to 720,                   // Tuvalu            +12:00
        "MHT" to 720,                   // Marshall Islands  +12:00
        "TOT" to 780,                   // Tonga             +13:00
        "PHOT" to 780,                  // Phoenix Islands   +13:00
        "LINT" to 840,                  // Line Islands      +14:00
    )

    // Human-readable display names for codes that are ambiguous or internal
    private val tzDisplayNames = mapOf(
        "CST_CN" to "CST (China)",
        "ISH" to "IST (Ireland)",
        "BST_BD" to "BST (Bangladesh)",
        "THA" to "ICT (Thailand)",
    )

    // Input aliases → internal code
    private val tzInputAliases = mapOf(
        "CHINA" to "CST_CN",
        "CN" to "CST_CN",
        "INDIA" to "IST",
        "IN" to "IST",
        "JAPAN" to "JST",
        "JP" to "JST",
        "KOREA" to "KST",
        "KR" to "KST",
        "SINGAPORE" to "SGT",
        "SG" to "SGT",
        "DUBAI" to "GST",
        "UAE" to "GST",
        "LONDON" to "BST",
        "PARIS" to "CET",
        "BERLIN" to "CET",
        "MOSCOW" to "MSK",
        "SYDNEY" to "AEST",
        "MELBOURNE" to "AEST",
        "NEWDELHI" to "IST",
        "MUMBAI" to "IST",
        "KOLKATA" to "IST",
        "LAHORE" to "PKT",
        "KARACHI" to "PKT",
        "DHAKA" to "BDT",
        "COLOMBO" to "SLT",
        "KATHMANDU" to "NPT",
        "BANGKOK" to "ICT",
        "JAKARTA" to "WIB",
        "BEIJING" to "CST_CN",
        "SHANGHAI" to "CST_CN",
        "HONGKONG" to "HKT",
        "HK" to "HKT",
        "TOKYO" to "JST",
        "SEOUL" to "KST",
        "AUCKLAND" to "NZST",
        "NZ" to "NZST",
        "CAIRO" to "EET",
        "NAIROBI" to "EAT",
        "LAGOS" to "WAT",
        "JOHANNESBURG" to "SAST",
        "TEHRAN" to "IRST",
        "KABUL" to "AFT",
        "NEPAL" to "NPT",
        "MYANMAR" to "MMT",
        "BURMA" to "MMT",
    )

    /**
     * Parses queries of the form:
     *  - "530 PST"           → 5:30 local time, convert TO PST
     *  - "530 in PST"        → same as above
     *  - "530 PST to IST"    → 5:30 PST, convert TO IST
     *  - "530 PST IST"       → same as above (no keyword)
     *  - "14:30 JST to UTC"  → 14:30 JST, convert TO UTC
     */
    fun parseAndConvert(query: String): SearchResult.TimeZone? {
        val normalized = query.trim().lowercase().replace(whitespaceRegex, " ")

        // Try 3-token patterns first
        p3.find(normalized)?.let { m ->
            return buildResult(m.groupValues[1], m.groupValues[2].uppercase(), m.groupValues[3].uppercase(), localSource = false)
        }

        p3b.find(normalized)?.let { m ->
            // Make sure neither group is "to" or "in" (to avoid false matches)
            val g2 = m.groupValues[2].uppercase()
            val g3 = m.groupValues[3].uppercase()
            if (g2 == "TO" || g2 == "IN" || g3 == "TO" || g3 == "IN") return@let
            return buildResult(m.groupValues[1], g2, g3, localSource = false)
        }

        // Try 2-token pattern
        p2.find(normalized)?.let { m ->
            return buildResult(m.groupValues[1], null, m.groupValues[2].uppercase(), localSource = true)
        }

        return null
    }

    private fun buildResult(
        timeStr: String,
        fromCode: String?,
        toCode: String,
        localSource: Boolean
    ): SearchResult.TimeZone? {
        val (hours, minutes) = parseTime(timeStr) ?: return null
        val resolvedTo = resolveCode(toCode) ?: return null
        val toOffset = tzOffsets[resolvedTo] ?: return null

        val fromOffset: Int
        val fromDisplay: String

        if (localSource || fromCode == null) {
            fromOffset = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000
            fromDisplay = getLocalTzAbbrev()
        } else {
            val resolvedFrom = resolveCode(fromCode) ?: return null
            fromOffset = tzOffsets[resolvedFrom] ?: return null
            fromDisplay = tzDisplayNames[resolvedFrom] ?: resolvedFrom
        }

        val inputTotalMin = hours * 60 + minutes
        val resultTotalMin = convertTime(inputTotalMin, fromOffset, toOffset)
        val toDisplay = tzDisplayNames[resolvedTo] ?: resolvedTo

        return SearchResult.TimeZone(
            inputTime = formatTime(inputTotalMin),
            fromTz = fromDisplay,
            toTz = toDisplay,
            result = formatTime(resultTotalMin),
            isFromLocal = localSource || fromCode == null
        )
    }

    private fun resolveCode(input: String): String? {
        val upper = input.uppercase()
        if (tzOffsets.containsKey(upper)) return upper
        val aliased = tzInputAliases[upper]
        if (aliased != null && tzOffsets.containsKey(aliased)) return aliased
        return null
    }

    private fun parseTime(timeStr: String): Pair<Int, Int>? {
        if (timeStr.contains(':')) {
            val parts = timeStr.split(':')
            if (parts.size != 2) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            if (h !in 0..23 || m !in 0..59) return null
            return Pair(h, m)
        }
        val num = timeStr.toIntOrNull() ?: return null
        return when (timeStr.length) {
            1, 2 -> if (num > 23) null else Pair(num, 0)
            3 -> {
                val h = num / 100; val m = num % 100
                if (h !in 0..23 || m !in 0..59) null else Pair(h, m)
            }
            4 -> {
                val h = num / 100; val m = num % 100
                if (h !in 0..23 || m !in 0..59) null else Pair(h, m)
            }
            else -> null
        }
    }

    /** Converts total minutes in [fromOffset] timezone to total minutes in [toOffset] timezone. */
    private fun convertTime(totalMinutes: Int, fromOffset: Int, toOffset: Int): Int {
        val utc = totalMinutes - fromOffset
        val result = utc + toOffset
        return ((result % 1440) + 1440) % 1440
    }

    private fun formatTime(totalMinutes: Int): String {
        val h = totalMinutes / 60
        val m = totalMinutes % 60
        val amPm = if (h < 12) "AM" else "PM"
        val display = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        return "%d:%02d %s".format(display, m, amPm)
    }

    private fun getLocalTzAbbrev(): String {
        val tz = TimeZone.getDefault()
        val offsetMin = tz.getOffset(System.currentTimeMillis()) / 60000
        // Try to match against our known list (prefer short codes)
        return tzOffsets.entries
            .filter { it.value == offsetMin && it.key.length in 2..5 }
            .minByOrNull { it.key.length }
            ?.key
            ?: "Local"
    }
}
