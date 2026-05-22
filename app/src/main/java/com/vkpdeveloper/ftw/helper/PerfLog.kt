package com.vkpdeveloper.ftw.helper

import android.os.SystemClock
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig

object PerfLog {
    private const val TAG = "FTWPerf"

    inline fun <T> measure(name: String, block: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        return try {
            block()
        } finally {
            log(name, SystemClock.elapsedRealtime() - start)
        }
    }

    fun log(name: String, durationMs: Long) {
        if (!BuildConfig.DEBUG) return
        Log.d(TAG, "$name=${durationMs}ms")
    }
}
