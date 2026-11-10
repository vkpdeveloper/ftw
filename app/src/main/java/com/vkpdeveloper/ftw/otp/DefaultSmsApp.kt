package com.vkpdeveloper.ftw.otp

import android.content.Context
import android.os.SystemClock
import android.provider.Telephony

/**
 * The default SMS app's package, cached for a minute. The notification
 * listener asks for it on every post, and each ask is a call into the system.
 */
object DefaultSmsApp {
    private const val TTL_MS = 60_000L

    @Volatile private var cached: String? = null
    @Volatile private var readAt = Long.MIN_VALUE

    fun get(context: Context): String? {
        val now = SystemClock.elapsedRealtime()
        if (readAt != Long.MIN_VALUE && now - readAt < TTL_MS) return cached
        val pkg = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        cached = pkg
        readAt = now
        return pkg
    }
}
