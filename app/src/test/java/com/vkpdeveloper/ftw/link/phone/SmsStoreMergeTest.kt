package com.vkpdeveloper.ftw.link.phone

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SmsStoreMergeTest {
    @Test
    fun sortedSmsAndMmsPagesMergeWithSmsFirstOnEqualTimes() {
        val sms = JSONArray().put(JSONObject().put("id", "s1").put("time", 500))
            .put(JSONObject().put("id", "s2").put("time", 300))
            .put(JSONObject().put("id", "s3").put("time", 300))
        val mms = listOf(
            JSONObject().put("id", "m1").put("time", 500),
            JSONObject().put("id", "m2").put("time", 300),
            JSONObject().put("id", "m3").put("time", 200),
        )
        val sorted = (0 until sms.length()).map { sms.getJSONObject(it) } + mms
        for (limit in 0..7) {
            val expected = sorted.sortedByDescending { it.optLong("time") }.take(limit).map { it.getString("id") }
            val actual = SmsStore.mergeMessages(sms, mms, limit)
            assertEquals(expected, (0 until actual.length()).map { actual.getJSONObject(it).getString("id") })
        }
        assertEquals(1, SmsStore.mergeMessages(JSONArray(), mms, 1).length())
        assertEquals(1, SmsStore.mergeMessages(sms, emptyList(), 1).length())
    }
}
