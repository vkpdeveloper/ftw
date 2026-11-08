package com.vkpdeveloper.ftw.chatgpt.tools

import java.util.Calendar
import java.util.TimeZone
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClockRequestTest {
    private fun at(hour: Int, minute: Int = 0): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata")).apply {
            clear()
            set(2026, Calendar.SEPTEMBER, 5, hour, minute, 0)
        }

    private fun alarm(hour: Int, minute: Int, period: String, now: Calendar): ClockRequest.Alarm =
        ClockRequest.parse(
            "set_alarm",
            JSONObject()
                .put("hour", hour)
                .put("minute", minute)
                .put("period", period)
                .put("label", JSONObject.NULL),
            now,
        ) as ClockRequest.Alarm

    @Test
    fun `bare time selects the nearest future AM or PM occurrence`() {
        assertEquals(7, alarm(7, 0, "nearest", at(6)).hour)
        assertEquals(19, alarm(7, 0, "nearest", at(7)).hour)
        assertEquals(19, alarm(7, 0, "nearest", at(15)).hour)
        assertEquals(7, alarm(7, 0, "nearest", at(19)).hour)
        assertEquals(7, alarm(7, 0, "nearest", at(23, 59)).hour)
        assertEquals(7, alarm(7, 30, "nearest", at(7, 29)).hour)
        assertEquals(19, alarm(7, 30, "nearest", at(7, 30)).hour)
    }

    @Test
    fun `morning evening noon midnight and explicit 24 hour preserve the requested period`() {
        assertEquals(7, alarm(7, 0, "am", at(15)).hour)
        assertEquals(19, alarm(7, 0, "pm", at(23)).hour)
        assertEquals(0, alarm(12, 0, "am", at(15)).hour)
        assertEquals(12, alarm(12, 0, "pm", at(15)).hour)
        assertEquals(0, alarm(12, 0, "nearest", at(13)).hour)
        assertEquals(12, alarm(12, 0, "nearest", at(0)).hour)
        assertEquals(0, alarm(0, 30, "24_hour", at(18)).hour)
        assertEquals(19, alarm(19, 0, "24_hour", at(21)).hour)
    }

    @Test
    fun `period and hour must agree before Android receives an alarm`() {
        listOf(0 to "nearest", 13 to "am", 19 to "pm", 7 to "morning", 7 to "").forEach {
            (hour, period) ->
            assertTrue(runCatching { alarm(hour, 0, period, at(6)) }.isFailure)
        }
    }

    @Test
    fun `alarm preserves midnight and nullable label`() {
        assertEquals(
            ClockRequest.Alarm(0, 0, null),
            ClockRequest.parse(
                "set_alarm",
                JSONObject("{\"hour\":0,\"minute\":0,\"label\":null}"),
            ),
        )
    }

    @Test
    fun `invalid alarm arguments cannot reach Android`() {
        listOf(
                "{\"hour\":24,\"minute\":0,\"label\":null}",
                "{\"hour\":5,\"minute\":60,\"label\":null}",
                "{\"hour\":5.5,\"minute\":0,\"label\":null}",
                "{\"hour\":\"5\",\"minute\":0,\"label\":null}",
                "{\"hour\":5,\"minute\":0}",
                "{\"hour\":5,\"minute\":0,\"label\":null,\"date\":\"2030-01-01\"}",
            )
            .forEach {
                assertTrue(
                    it,
                    runCatching { ClockRequest.parse("set_alarm", JSONObject(it)) }.isFailure,
                )
            }
    }

    @Test
    fun `timer allows a whole second through one day`() {
        listOf(1, 600, 86400).forEach {
            assertEquals(
                ClockRequest.Timer(it, "Tea"),
                ClockRequest.parse(
                    "start_timer",
                    JSONObject().put("seconds", it).put("label", "Tea"),
                ),
            )
        }
        listOf(-1, 0, 86401, 1.5).forEach {
            assertTrue(
                runCatching {
                        ClockRequest.parse(
                            "start_timer",
                            JSONObject().put("seconds", it).put("label", JSONObject.NULL),
                        )
                    }
                    .isFailure
            )
        }
    }

    @Test
    fun `in_minutes counts from now on the phone, across midnight`() {
        fun inMinutes(minutes: Int, now: Calendar) =
            ClockRequest.parse(
                "set_alarm",
                JSONObject()
                    .put("hour", JSONObject.NULL)
                    .put("minute", JSONObject.NULL)
                    .put("period", "nearest")
                    .put("in_minutes", minutes)
                    .put("label", JSONObject.NULL),
                now,
            ) as ClockRequest.Alarm
        inMinutes(45, at(0, 55)).let { assertEquals(1 to 40, it.hour to it.minute) }
        inMinutes(90, at(23, 50)).let { assertEquals(1 to 20, it.hour to it.minute) }
    }

    @Test
    fun `a clock time still needs hour and minute when in_minutes is null`() {
        val args = JSONObject()
            .put("hour", JSONObject.NULL)
            .put("minute", JSONObject.NULL)
            .put("period", "nearest")
            .put("in_minutes", JSONObject.NULL)
            .put("label", JSONObject.NULL)
        assertThrows(ToolInputException::class.java) { ClockRequest.parse("set_alarm", args, at(9)) }
    }
}
