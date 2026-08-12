package com.vkpdeveloper.ftw.chatgpt.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexResponseRetryTest {
    @Test
    fun `transient response failures are retryable`() {
        assertTrue(isRetryableResponseFailure("server_overloaded", "No capacity"))
        assertTrue(isRetryableResponseFailure(null, "Our servers are currently overloaded. Please try again later."))
        assertTrue(isRetryableResponseFailure("timeout", "Request failed"))
    }

    @Test
    fun `permanent response failures are not retryable`() {
        assertFalse(isRetryableResponseFailure("invalid_request_error", "Invalid tool schema"))
        assertFalse(isRetryableResponseFailure("billing_error", "Credit balance is too low"))
    }
}
