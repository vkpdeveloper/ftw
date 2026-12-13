package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * The dim line under an app in the Notifications view: how many are waiting
 * and how long ago the newest came, "3 · 12 min". Never what they say.
 */
object NotificationDetail {
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    fun label(count: Int?, newestAt: Long?, now: Long): String? {
        val age = newestAt?.takeIf { it > 0L }?.let { age(now - it) }
        val many = count?.takeIf { it > 0 }?.toString()
        return listOfNotNull(many, age).joinToString(" · ").ifEmpty { null }
    }

    /** "now", "12 min", "3 h" or "2 d". */
    fun age(millis: Long): String = when {
        millis < MINUTE -> "now"
        millis < HOUR -> "${millis / MINUTE} min"
        millis < DAY -> "${millis / HOUR} h"
        else -> "${millis / DAY} d"
    }
}

/** The time now, moved on at each new minute while the screen is in front. */
@Composable
fun rememberMinuteNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(60_000L - now % 60_000L)
            }
        }
    }
    return now
}
