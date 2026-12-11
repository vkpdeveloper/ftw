package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.analytics.Analytics.Feature
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkTextsUsageTest {
    @Test
    fun pictureTextsCountAsTexts() {
        assertEquals(Feature.COMPUTER_SMS, LinkFeatures.usageOf("mms.send"))
        assertEquals(Feature.COMPUTER_SMS, LinkFeatures.usageOf("sms.thumb"))
        assertEquals(Feature.COMPUTER_SMS, LinkFeatures.usageOf("sms.part"))
    }

    @Test
    fun callHistoryCountsAsCalls() {
        assertEquals(Feature.COMPUTER_CALLS, LinkFeatures.usageOf("calllog.list"))
    }
}
