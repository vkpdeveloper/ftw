package com.vkpdeveloper.ftw.notifications

import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Packages that currently have a notification waiting, newest first. Fed by
 * the app's notification listener; read by the home screen's Notifications
 * view and the dots next to Essentials. Only the posting package is kept,
 * never the notification's title or text.
 */
object NotifiedApps {

    /** Package name → post time of its newest waiting notification. */
    private val waiting = MutableStateFlow<Map<String, Long>>(emptyMap())
    val packages: StateFlow<Map<String, Long>> = waiting

    /** True while the system has the listener bound. */
    @Volatile
    var connected: Boolean = false
        private set

    fun onConnected(active: Array<StatusBarNotification>?, ownPackage: String) {
        connected = true
        val next = HashMap<String, Long>()
        active.orEmpty().filter { it.counts(ownPackage) }.forEach { sbn ->
            next[sbn.packageName] = maxOf(next[sbn.packageName] ?: 0L, sbn.postTime)
        }
        waiting.value = next
    }

    fun onDisconnected() {
        connected = false
    }

    fun onPosted(sbn: StatusBarNotification, ownPackage: String) {
        if (!sbn.counts(ownPackage)) return
        waiting.update { it + (sbn.packageName to maxOf(it[sbn.packageName] ?: 0L, sbn.postTime)) }
    }

    /**
     * A removal only tells us one notification went away, so re-derive the
     * package's entry from what is still active.
     */
    fun onRemoved(sbn: StatusBarNotification, active: Array<StatusBarNotification>?, ownPackage: String) {
        val newest = active.orEmpty()
            .filter { it.packageName == sbn.packageName && it.counts(ownPackage) }
            .maxOfOrNull { it.postTime }
        waiting.update { if (newest == null) it - sbn.packageName else it + (sbn.packageName to newest) }
    }

    // Ongoing and foreground-service notifications (music, navigation,
    // downloads) are not something "waiting" for the user.
    private fun StatusBarNotification.counts(ownPackage: String): Boolean =
        isClearable && !isOngoing && packageName != ownPackage
}
