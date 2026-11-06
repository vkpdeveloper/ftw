package com.vkpdeveloper.ftw.config

import com.vkpdeveloper.ftw.offers.OfferCorrection
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class OffersConfigTest {
    @Test
    fun `offers survive config serialization`() {
        val offers = OffersConfig(
            enabled = true,
            corrections = listOf(
                OfferCorrection("in.swiggy.android", hold = false, titlePattern = "order # is on the way"),
                OfferCorrection("com.myntra.android", hold = true, channelId = "marketing"),
            ),
        )
        val restored = AppConfig.fromJson(JSONObject(AppConfig(offers = offers).toJson().toString()))
        assertEquals(offers, restored.offers)
    }

    @Test
    fun `a file from before offers reads as off, and broken corrections are dropped`() {
        assertEquals(OffersConfig(), AppConfig.fromJson(JSONObject("{}")).offers)
        val json = """{"offers":{"enabled":true,"corrections":[{"package":"a"},{"hold":true,"title":"x"},{"package":"b","hold":true,"title":"sale"}]}}"""
        assertEquals(
            listOf(OfferCorrection("b", hold = true, titlePattern = "sale")),
            AppConfig.fromJson(JSONObject(json)).offers.corrections,
        )
    }
}
