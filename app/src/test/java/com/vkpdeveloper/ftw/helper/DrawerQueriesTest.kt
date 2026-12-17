package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tricky things people type into drawer search, against a phone's worth of
 * app names, and the app each should put first. Text match only: usage
 * reorders inside a tier on a real phone, so no case here is a tie.
 */
class DrawerQueriesTest {
    private val apps = listOf(
        "WhatsApp", "WhatsApp Business", "YouTube", "YouTube Music", "Google Pay", "PhonePe", "Paytm",
        "Google Maps", "Gmail", "Google", "Chrome", "Camera", "Calculator", "Calendar", "Clock", "Contacts",
        "Phone", "Messages", "Settings", "Spotify", "Instagram", "LinkedIn", "Amazon Shopping", "Flipkart",
        "Swiggy", "Zomato", "Uber", "Ola", "IRCTC Rail Connect", "SBI YONO", "HDFC Bank", "ICICI iMobile Pay",
        "Truecaller", "Hotstar", "JioCinema", "Netflix", "Amazon Prime Video", "Google Photos", "Files by Google",
        "Play Store", "Google Drive", "Microsoft Teams", "Zoom", "Slack", "Notion", "1mg", "Zee5",
        "Café Coffee Day", "Domino's Pizza", "McDonald's", "Big Basket", "Blinkit", "Zepto",
        "Microsoft Word", "Facebook", "X", "Xender", "Telegram", "Meesho", "Weather", "Gallery", "Music",
        "Times of India", "हिन्दी समाचार", "Google Forms",
    ).map { it to SearchMatcher.Prepared(it) }

    private fun first(query: String): String? {
        val q = SearchMatcher.Prepared(query)
        return apps.map { (name, p) -> name to SearchMatcher.nameScore(q, p) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .firstOrNull()?.first
    }

    private val cases = listOf(
        "whatsapp" to "WhatsApp",
        "whats bus" to "WhatsApp Business",
        "wa bus" to "WhatsApp Business",
        "yt" to "YouTube",
        "ytm" to "YouTube Music",
        "yt music" to "YouTube Music",
        "ytmusic" to "YouTube Music",
        "gpay" to "Google Pay",
        "g pay" to "Google Pay",
        "pp" to "PhonePe",
        "phonepe" to "PhonePe",
        "phone pe" to "PhonePe",
        "goo ma" to "Google Maps",
        "gmaps" to "Google Maps",
        "maps google" to "Google Maps",
        "gphotos" to "Google Photos",
        "prime video" to "Amazon Prime Video",
        "amazon prime" to "Amazon Prime Video",
        "irctc" to "IRCTC Rail Connect",
        "yono" to "SBI YONO",
        "imobile" to "ICICI iMobile Pay",
        "linked in" to "LinkedIn",
        "dominos" to "Domino's Pizza",
        "mcdonalds" to "McDonald's",
        "cafe coffee" to "Café Coffee Day",
        "ccd" to "Café Coffee Day",
        "bigbasket" to "Big Basket",
        "zee 5" to "Zee5",
        "1mg" to "1mg",
        "spotfy" to "Spotify",
        "instagarm" to "Instagram",
        "teams" to "Microsoft Teams",
        "play store" to "Play Store",
        "playstore" to "Play Store",
        "drive" to "Google Drive",
        // Short forms and nicknames.
        "ms teams" to "Microsoft Teams",
        "msteams" to "Microsoft Teams",
        "msword" to "Microsoft Word",
        "mic tms" to "Microsoft Teams",
        "msg" to "Messages",
        "stngs" to "Settings",
        "fb" to "Facebook",
        "twitter" to "X",
        "tg" to "Telegram",
        // Two typos in one word, and a typo in each word.
        "instgarm" to "Instagram",
        "calcylatpr" to "Calculator",
        "gogle mpas" to "Google Maps",
        // Hindi typed in English letters.
        "samachar" to "हिन्दी समाचार",
        "hindi" to "हिन्दी समाचार",
        "watsap" to "WhatsApp",
        "misho" to "Meesho",
        "ghadi" to "Clock",
        "mausam" to "Weather",
        "tasveer" to "Gallery",
    )

    @Test
    fun `each tricky query puts the right app first`() {
        val misses = cases.filter { (q, want) -> first(q) != want }.map { (q, want) -> "\"$q\" wanted $want, got ${first(q)}" }
        assertEquals(misses.joinToString("\n"), emptyList<String>(), misses)
    }
}
