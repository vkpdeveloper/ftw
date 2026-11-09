package com.vkpdeveloper.ftw.chatgpt.history

import android.os.SystemClock
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig

/**
 * Debug builds log how long history and a chat take to show:
 * `adb logcat -s ChatTiming`. Each [start] resets its clock; [mark] logs the
 * time since then.
 */
internal object ChatTiming {
    private val started = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun start(name: String) {
        if (BuildConfig.DEBUG) started[name] = SystemClock.elapsedRealtime()
    }

    fun mark(name: String, what: String) {
        if (!BuildConfig.DEBUG) return
        val at = started[name] ?: return
        Log.d("ChatTiming", "$name: $what after ${SystemClock.elapsedRealtime() - at} ms")
    }
}
