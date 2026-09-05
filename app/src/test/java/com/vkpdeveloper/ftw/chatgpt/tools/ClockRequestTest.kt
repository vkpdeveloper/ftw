package com.vkpdeveloper.ftw.chatgpt.tools

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClockRequestTest {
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
}
