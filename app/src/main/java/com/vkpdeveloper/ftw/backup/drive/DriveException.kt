package com.vkpdeveloper.ftw.backup.drive

import org.json.JSONObject
import java.io.IOException

/**
 * A Drive API error, classified so callers know whether retrying is worth it.
 *
 * The distinction matters most for the daily worker: retrying a full Drive on a
 * 15-minute backoff would burn battery forever and never succeed, so quota
 * errors must terminate the run rather than reschedule it.
 */
class DriveException(
    message: String,
    val statusCode: Int,
    val reason: String? = null,
) : IOException(message) {

    /** Drive is full. Terminal — the user has to free space or buy storage. */
    val isQuotaExceeded: Boolean
        get() = statusCode == 403 && reason in setOf("storageQuotaExceeded", "quotaExceeded")

    /** Throttling or a transient server fault: back off and try again. */
    val isRetryable: Boolean
        get() = when {
            isQuotaExceeded -> false
            statusCode == 403 -> reason in setOf("rateLimitExceeded", "userRateLimitExceeded")
            statusCode == 429 -> true
            statusCode >= 500 -> true
            else -> false
        }

    val isUnauthorized: Boolean get() = statusCode == 401

    val isNotFound: Boolean get() = statusCode == 404

    /** Copy suitable for showing in Settings. */
    fun userMessage(): String = when {
        isQuotaExceeded -> "Google Drive is full. Free up space and try again."
        isUnauthorized -> "Google Drive sign-in expired. Sign in again."
        isNotFound -> "That backup no longer exists in Drive."
        isRetryable -> "Google Drive is temporarily unavailable. We'll retry."
        else -> "Google Drive returned an error ($statusCode)."
    }

    companion object {
        /**
         * Parse Drive's error envelope:
         * `{"error":{"code":403,"message":"…","errors":[{"reason":"storageQuotaExceeded"}]}}`
         */
        fun from(statusCode: Int, body: String?): DriveException {
            val parsed = runCatching {
                val error = JSONObject(body.orEmpty()).getJSONObject("error")
                val reason = error.optJSONArray("errors")
                    ?.optJSONObject(0)
                    ?.optString("reason")
                    ?.takeIf(String::isNotBlank)
                error.optString("message").takeIf(String::isNotBlank) to reason
            }.getOrNull()
            return DriveException(
                message = parsed?.first ?: "Drive request failed with HTTP $statusCode",
                statusCode = statusCode,
                reason = parsed?.second,
            )
        }
    }
}
