package com.vkpdeveloper.ftw.notifications

import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

    /**
     * Every waiting notification by key, so a removal can re-derive its
     * package's entry without asking the system for the whole shade again.
     */
    private val byKey = HashMap<String, Waiting>()

    private data class Waiting(val packageName: String, val postTime: Long)

    /** True while the system has the listener bound. */
    @Volatile
    var connected: Boolean = false
        private set

    @Synchronized
    fun onConnected(active: Array<StatusBarNotification>?, ownPackage: String) {
        connected = true
        byKey.clear()
        active.orEmpty().filter { it.counts(ownPackage) }.forEach { byKey[it.key] = Waiting(it.packageName, it.postTime) }
        val next = HashMap<String, Long>()
        byKey.values.forEach { next[it.packageName] = maxOf(next[it.packageName] ?: 0L, it.postTime) }
        waiting.value = next
    }

    fun onDisconnected() {
        connected = false
    }

    @Synchronized
    fun onPosted(sbn: StatusBarNotification, ownPackage: String) {
        if (!sbn.counts(ownPackage)) {
            // An update can turn a waiting notification ongoing.
            if (byKey.remove(sbn.key) != null) refresh(sbn.packageName)
            return
        }
        byKey[sbn.key] = Waiting(sbn.packageName, sbn.postTime)
        val newest = maxOf(waiting.value[sbn.packageName] ?: 0L, sbn.postTime)
        if (waiting.value[sbn.packageName] != newest) waiting.value = waiting.value + (sbn.packageName to newest)
    }

    @Synchronized
    fun onRemoved(sbn: StatusBarNotification) {
        if (byKey.remove(sbn.key) != null) refresh(sbn.packageName)
    }

    /** Re-derives [pkg]'s entry from what is still waiting. */
    private fun refresh(pkg: String) {
        val newest = byKey.values.filter { it.packageName == pkg }.maxOfOrNull { it.postTime }
        waiting.value = if (newest == null) waiting.value - pkg else waiting.value + (pkg to newest)
    }

    // Ongoing and foreground-service notifications (music, navigation,
    // downloads) are not something "waiting" for the user.
    private fun StatusBarNotification.counts(ownPackage: String): Boolean =
        isClearable && !isOngoing && packageName != ownPackage
}
