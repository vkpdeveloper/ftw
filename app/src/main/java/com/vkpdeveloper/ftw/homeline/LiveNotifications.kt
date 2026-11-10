package com.vkpdeveloper.ftw.homeline

import android.app.Notification
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Which notifications are live: a ride on its way, an order being made, an
 * upload, a running task. Read from standard signals only, so it works for
 * any app without a list of packages:
 * - Android 16 Live Updates: promoted ongoing, or asking to be, or [Notification.ProgressStyle].
 * - Ongoing notifications in a live category (navigation, location sharing, progress, status).
 * - Ongoing notifications with a progress bar that has an end.
 *
 * Media, calls, alarms, group summaries, the system and FTW itself never
 * count, and neither does a plain foreground service ("Syncing", "VPN on").
 */
object LiveNotificationRule {
    // Notification.EXTRA_REQUEST_PROMOTED_ONGOING, public from API 37.
    // NotificationCompat writes this same key on every version.
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val PROGRESS_STYLE = "android.app.Notification\$ProgressStyle"

    // Not public: ProgressStyle's stage markers (picked up, on the way, arrived).
    private const val EXTRA_PROGRESS_POINTS = "android.progressPoints"

    private val TRIP_CATEGORIES = setOf(Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_LOCATION_SHARING)
    private val LIVE_CATEGORIES = TRIP_CATEGORIES + setOf(Notification.CATEGORY_PROGRESS, Notification.CATEGORY_STATUS)
    private val NEVER_CATEGORIES = setOf(
        Notification.CATEGORY_CALL,
        Notification.CATEGORY_MISSED_CALL,
        Notification.CATEGORY_ALARM,
    )
    private val SYSTEM_PACKAGES = setOf("android", "com.android.systemui")

    /**
     * [HomeLineKind.ORDER] for rides and deliveries, [HomeLineKind.LIVE] for
     * other live notifications, or null when it doesn't belong on home.
     */
    fun kindOf(n: Notification, packageName: String, ownPackage: String): HomeLineKind? {
        if (packageName == ownPackage || packageName in SYSTEM_PACKAGES) return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val extras = n.extras
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION) || "MediaStyle" in template || "CallStyle" in template) return null
        if (n.category in NEVER_CATEGORIES) return null
        if (title(n).isBlank()) return null

        val promoted = isPromoted(n)
        // CATEGORY_TRANSPORT is media playback controls, not a ride.
        if (n.category == Notification.CATEGORY_TRANSPORT && !promoted) return null
        val progressStyle = template == PROGRESS_STYLE
        val ongoing = n.flags and Notification.FLAG_ONGOING_EVENT != 0
        val live = promoted || progressStyle || (ongoing && (n.category in LIVE_CATEGORIES || hasEndedProgress(n)))
        if (!live) return null

        val trip = n.category in TRIP_CATEGORIES || (progressStyle && hasStagePoints(extras))
        return if (trip) HomeLineKind.ORDER else HomeLineKind.LIVE
    }

    @Suppress("DEPRECATION")
    private fun hasStagePoints(extras: android.os.Bundle): Boolean = when (val points = extras.get(EXTRA_PROGRESS_POINTS)) {
        is Collection<*> -> points.isNotEmpty()
        is Array<*> -> points.isNotEmpty()
        else -> false
    }

    fun isPromoted(n: Notification): Boolean {
        if (n.extras.getBoolean(EXTRA_REQUEST_PROMOTED_ONGOING)) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            n.flags and Notification.FLAG_PROMOTED_ONGOING != 0
    }

    fun title(n: Notification): String =
        (n.extras.getCharSequence(Notification.EXTRA_TITLE) ?: n.extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
            ?.toString()?.trim().orEmpty()

    /**
     * The short status: the notification's text, led by its Live Update chip
     * text ("5 min") when the rest doesn't already say it.
     */
    fun status(n: Notification): String {
        val text = (n.extras.getCharSequence(Notification.EXTRA_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
            ?.toString()?.trim().orEmpty()
        val chip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) n.shortCriticalText?.trim().orEmpty() else ""
        if (chip.isEmpty() || chip in text || chip in title(n)) return text
        return if (text.isEmpty()) chip else "$chip  ·  $text"
    }

    /** 0-100 for a progress bar with an end, else null. */
    fun percent(n: Notification): Int? {
        if (!hasEndedProgress(n)) return null
        val max = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX)
        return (n.extras.getInt(Notification.EXTRA_PROGRESS) * 100 / max).coerceIn(0, 100)
    }

    private fun hasEndedProgress(n: Notification): Boolean =
        n.extras.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 && !n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
}

/**
 * Live notifications right now, by notification key. Fed by the app's one
 * notification listener; read by home's line. Kept in memory only.
 */
object LiveLines {
    private val current = MutableStateFlow<Map<String, LiveLine>>(emptyMap())
    val lines: StateFlow<Map<String, LiveLine>> = current
    private val labels = ConcurrentHashMap<String, String>()

    fun onConnected(context: Context, active: Array<StatusBarNotification>?, ownPackage: String) {
        current.value = active.orEmpty().mapNotNull { read(context, it, ownPackage) }.associateBy { it.key }
    }

    fun onDisconnected() {
        current.value = emptyMap()
    }

    fun onPosted(context: Context, sbn: StatusBarNotification, ownPackage: String) {
        val line = read(context, sbn, ownPackage)
        val old = current.value[sbn.key]
        // Most posts (media players, chats) were never live lines; and a re-post
        // that only moves the post time changes nothing on home.
        if (line == null && old == null) return
        if (line != null && old != null && old.copy(postTime = line.postTime) == line) return
        current.update { if (line == null) it - sbn.key else it + (sbn.key to line) }
    }

    fun onRemoved(sbn: StatusBarNotification) {
        if (sbn.key !in current.value) return
        current.update { it - sbn.key }
    }

    fun read(context: Context, sbn: StatusBarNotification, ownPackage: String): LiveLine? {
        val n = sbn.notification ?: return null
        val kind = LiveNotificationRule.kindOf(n, sbn.packageName, ownPackage) ?: return null
        return LiveLine(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = label(context, sbn.packageName),
            kind = kind,
            title = LiveNotificationRule.title(n),
            status = LiveNotificationRule.status(n),
            percent = if (kind == HomeLineKind.LIVE) LiveNotificationRule.percent(n) else null,
            contentIntent = n.contentIntent,
            postTime = sbn.postTime,
        )
    }

    private fun label(context: Context, pkg: String): String = labels.getOrPut(pkg) {
        val pm = context.packageManager
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }
}
