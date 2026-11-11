package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.analytics.Analytics.Feature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkUsageTest {
    @Test
    fun requestsMapToTheirFeatureGroup() {
        assertEquals(Feature.COMPUTER_NOTIFICATIONS, LinkFeatures.usageOf("app.icon"))
        assertEquals(Feature.COMPUTER_APPS, LinkFeatures.usageOf("app.open"))
        assertEquals(Feature.COMPUTER_CALLS, LinkFeatures.usageOf("contacts.search"))
        assertEquals(Feature.COMPUTER_PHONE_FILES, LinkFeatures.usageOf("files.put"))
        assertEquals(Feature.COMPUTER_FILES, LinkFeatures.usageOf("file.offer"))
        assertEquals(Feature.COMPUTER_DEVICE, LinkFeatures.usageOf("find.ring"))
    }

    @Test
    fun sessionMessagesAreNotUsage() {
        listOf("hello", "ping", "pong", "unpair", "stream.ack", "stream.end", "pair.no").forEach {
            assertNull(it, LinkFeatures.usageOf(it))
        }
    }
}
