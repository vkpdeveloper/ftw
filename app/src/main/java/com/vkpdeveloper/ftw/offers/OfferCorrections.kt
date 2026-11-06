package com.vkpdeveloper.ftw.offers

import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray

/**
 * The user's corrections, kept in Prefs as JSON and mirrored to config.json
 * under `offers.corrections`. Parsed once per change, since the listener
 * reads them for every notification.
 */
object OfferCorrections {

    @Volatile
    private var cached: Pair<String, List<OfferCorrection>> = "" to emptyList()

    fun parse(json: String): List<OfferCorrection> =
        if (json.isBlank()) emptyList()
        else runCatching { OfferCorrection.listFromJson(JSONArray(json)) }.getOrDefault(emptyList())

    fun serialize(list: List<OfferCorrection>): String =
        if (list.isEmpty()) "" else OfferCorrection.listToJson(list).toString()

    fun load(prefs: Prefs): List<OfferCorrection> {
        val json = prefs.offerCorrectionsJson
        val hit = cached
        if (hit.first == json) return hit.second
        return parse(json).also { cached = json to it }
    }

    fun add(prefs: Prefs, correction: OfferCorrection) {
        prefs.offerCorrectionsJson = serialize(OfferClassifier.withCorrection(load(prefs), correction).takeLast(MAX))
    }

    /** Oldest corrections drop off past this, so the list can't grow forever. */
    private const val MAX = 300
}
