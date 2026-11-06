package com.vkpdeveloper.ftw.chatgpt.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexResponseFailureTest {
    @Test
    fun `a used up plan is never retried and carries its reset time`() {
        val failure = responseFailure(
            429,
            """{"error":{"type":"usage_limit_reached","message":"The usage limit has been reached","resets_at":1800000000}}""",
        )
        assertTrue(failure is CodexUsageLimitException)
        assertFalse(failure.retryable)
        assertEquals(1_800_000_000_000L, (failure as CodexUsageLimitException).resetsAtEpochMs)
    }

    @Test
    fun `reset in seconds counts from now`() {
        val failure = responseFailure(
            429,
            """{"error":{"type":"usage_limit_reached","resets_in_seconds":60}}""",
            nowEpochMs = 1_000L,
        ) as CodexUsageLimitException
        assertEquals(61_000L, failure.resetsAtEpochMs)
    }

    @Test
    fun `a used up plan with no reset time still stops retrying`() {
        val failure = responseFailure(429, """{"error":{"code":"usage_limit_reached"}}""")
        assertTrue(failure is CodexUsageLimitException)
        assertNull((failure as CodexUsageLimitException).resetsAtEpochMs)
    }

    @Test
    fun `an answer cut short completes with its reason instead of failing`() {
        val event = CodexSseParser.parse(
            """{"type":"response.incomplete","response":{"id":"r1","incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":10,"output_tokens":4000}}}""",
        )
        assertTrue(event is CodexStreamEvent.Completed)
        assertEquals("max_output_tokens", (event as CodexStreamEvent.Completed).incompleteReason)
        assertNull((CodexSseParser.parse("""{"type":"response.completed","response":{"id":"r2"}}""") as CodexStreamEvent.Completed).incompleteReason)
    }

    @Test
    fun `a plain rate limit and server errors are still retried`() {
        assertTrue(responseFailure(429, """{"error":{"type":"rate_limit_exceeded"}}""").retryable)
        assertTrue(responseFailure(429, "not json").retryable)
        assertTrue(responseFailure(503, null).retryable)
        assertFalse(responseFailure(400, """{"error":{"message":"bad"}}""").retryable)
    }
}
