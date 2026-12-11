package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.homeline.LiveLines
import com.vkpdeveloper.ftw.notifications.NotificationHider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * `notifications`: mirrors the shade to computers through the app's one
 * notification listener.
 *
 * A computer only sees what the phone itself still shows. The Offers filter
 * cancels held ads and Do Not Disturb hiding snoozes notifications as they
 * arrive, so each one is forwarded a moment later and only if it is still in
 * the shade. Deep mode's blocked apps stay back while a session runs, and
 * apps turned off in Settings > Computers > Notifications always do.
 * Ongoing, live and media notifications never go this way (live ones have
 * [LinkLive], media has `media.*`).
 *
 * The one exception is Show during Do Not Disturb ([LinkDnd]): while it
 * applies, what FTW hides on the phone still goes to computers, and stays
 * there while it is hidden.
 */
object LinkNotifications {
    private const val SETTLE_MS = 400L

    private val handler = Handler(Looper.getMainLooper())
    private var listener = WeakReference<NotificationListenerService>(null)
    /** Keys sent to computers with their app, so removals are only sent for those. */
    private val forwarded = ConcurrentHashMap<String, String>()
    /**
     * Keys FTW hid on the phone that computers still show, for Show during
     * Do Not Disturb. Only an end that is not FTW's own snooze takes them off.
     */
    private val shownWhileHidden: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val labels = ConcurrentHashMap<String, String>()

    fun onConnected(service: NotificationListenerService) {
        listener = WeakReference(service)
    }

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        listener = WeakReference(service)
        LinkCalls.onNotification(service, sbn)
        if (!Link.hasReady || !LinkFeatures.notifications(service)) return
        if (!forwardable(service, sbn)) return
        val key = sbn.key
        handler.postDelayed({
            val showing = active(service).firstOrNull { it.key == key }
            if (showing != null) shownWhileHidden -= key
            // A hidden one goes only while Show during Do Not Disturb still applies, so a key
            // left over from before (its app cleared it while snoozed) never sends one now.
            val live = showing ?: sbn.takeIf { key in shownWhileHidden && LinkDnd.showsThrough(service) } ?: return@postDelayed
            forwarded[key] = live.packageName
            Link.broadcast(toJson(service, live).put("t", "notif.posted"))
        }, SETTLE_MS)
    }

    /**
     * [reason] is the listener's `REASON_*`, or 0 before Android 8, which
     * gives none. A snooze FTW made for Do Not Disturb hiding leaves the
     * notification on computers while Show during Do Not Disturb applies.
     */
    fun onRemoved(context: Context, sbn: StatusBarNotification, reason: Int = 0) {
        LinkCalls.onNotificationRemoved(sbn)
        val key = sbn.key
        if (reason == NotificationListenerService.REASON_SNOOZED && keepsWhileHidden(context, sbn)) {
            shownWhileHidden += key
            return
        }
        shownWhileHidden -= key
        if (forwarded.remove(key) == null) return
        Link.broadcast(JSONObject().put("t", "notif.removed").put("key", key))
    }

    private fun keepsWhileHidden(context: Context, sbn: StatusBarNotification): Boolean {
        if (!NotificationHider.isHidden(context, sbn.key)) return false
        // When Do Not Disturb ends, FTW brings hidden ones back with one more
        // short snooze; computers keep them through it instead of blinking.
        if (sbn.key in shownWhileHidden) return true
        return Link.hasReady && LinkFeatures.notifications(context) && LinkDnd.showsThrough(context) && forwardable(context, sbn)
    }

    fun list(context: Context): JSONObject {
        val service = requireListener()
        val items = JSONArray()
        (active(service) + hiddenForComputers(service)).filter { forwardable(context, it) }.forEach {
            forwarded[it.key] = it.packageName
            items.put(toJson(context, it))
        }
        return JSONObject().put("items", items)
    }

    /**
     * What FTW hides on the phone right now that computers still get, for
     * Show during Do Not Disturb. Empty when it does not apply.
     */
    private fun hiddenForComputers(service: NotificationListenerService): List<StatusBarNotification> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyList()
        if (!LinkDnd.showsThrough(service)) return emptyList()
        val snoozed = runCatching { service.snoozedNotifications?.toList() }.getOrNull().orEmpty()
        // Same rules as what is showing: apps turned off for computers and deep mode's blocked apps stay back,
        // also for replies and buttons from a computer.
        return snoozed.filter { NotificationHider.isHidden(service, it.key) && forwardable(service, it) }
            .onEach { shownWhileHidden += it.key }
    }

    /**
     * Takes back what computers already show from apps that were just turned
     * off, and what is hidden on the phone once Show during Do Not Disturb no
     * longer applies.
     */
    fun retractTurnedOff(context: Context) {
        val off = Prefs(context).companionNotificationsOff
        val applies = LinkFeatures.notifications(context) && LinkDnd.showsThrough(context)
        val hidden = if (applies) emptySet<String>() else shownWhileHidden.toSet()
        shownWhileHidden -= hidden
        val retract = forwarded.filter { (key, pkg) -> pkg in off || key in hidden }.keys
        // An app turned off keeps none of its hidden ones on computers either.
        shownWhileHidden -= retract
        retract.forEach { key ->
            if (forwarded.remove(key) != null) Link.broadcast(JSONObject().put("t", "notif.removed").put("key", key))
        }
    }

    fun dismiss(key: String) {
        val service = listener.get() ?: return
        val sbn = runCatching { find(key) }.getOrNull() ?: return
        runCatching { service.cancelNotification(sbn.key) }
        onCancelledWhileHidden(sbn.key)
    }

    /**
     * FTW cleared [key] itself (a dismissal from a computer, or the Offers
     * filter holding it). Android may not report clearing one that is
     * snoozed, so computers that still show it hear it from here.
     */
    fun onCancelledWhileHidden(key: String) {
        if (shownWhileHidden.remove(key) && forwarded.remove(key) != null) {
            Link.broadcast(JSONObject().put("t", "notif.removed").put("key", key))
        }
    }

    fun reply(key: String, text: String) {
        val sbn = find(key)
        val action = sbn.notification.actions.orEmpty().firstOrNull { action ->
            action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
        } ?: throw LinkError.unsupported("This one has no reply box")
        val inputs = action.remoteInputs.filter { it.allowFreeFormInput }.toTypedArray()
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, fill, results)
        runCatching { action.actionIntent.send(listener.get(), 0, fill) }
            .onFailure { throw LinkError.failed("The app did not take the reply") }
    }

    fun action(key: String, actionId: String) {
        val sbn = find(key)
        val action = sbn.notification.actions.orEmpty().getOrNull(actionId.toIntOrNull() ?: -1)
            ?: throw LinkError.notFound("That button is gone")
        runCatching { action.actionIntent.send() }
            .onFailure { throw LinkError.failed("The app did not take it") }
    }

    fun icon(context: Context, pkg: String): JSONObject {
        val drawable = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
            ?: throw LinkError.notFound()
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return JSONObject().put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    /**
     * The live notification behind [key] while computers may still reach it:
     * it was forwarded, is still in the shade, and would still be forwarded
     * now (its app not turned off since, deep mode not holding it back).
     */
    fun reachable(context: Context, key: String): StatusBarNotification? {
        if (!forwarded.containsKey(key)) return null
        val service = listener.get() ?: return null
        return active(service).firstOrNull { it.key == key }?.takeIf { forwardable(context, it) }
            ?: hiddenForComputers(service).firstOrNull { it.key == key }
    }

    private fun requireListener(): NotificationListenerService =
        listener.get() ?: throw LinkError.denied("Notification access is off")

    private fun active(service: NotificationListenerService): List<StatusBarNotification> =
        runCatching { service.activeNotifications.toList() }.getOrDefault(emptyList())

    /**
     * A notification computers may act on: one this phone forwarded to them
     * that is still in the shade (or hidden for Show during Do Not Disturb)
     * and still forwardable now, so a guessed key never reaches apps turned
     * off for computers, held back by deep mode or never sent.
     */
    private fun find(key: String): StatusBarNotification {
        val service = requireListener()
        if (!forwarded.containsKey(key)) throw LinkError.notFound("That notification is gone")
        return active(service).firstOrNull { it.key == key && forwardable(service, it) }
            ?: hiddenForComputers(service).firstOrNull { it.key == key }
            ?: throw LinkError.notFound("That notification is gone")
    }

    private fun forwardable(context: Context, sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        if (sbn.packageName == context.packageName) return false
        if (sbn.packageName in Prefs(context).companionNotificationsOff) return false
        if (sbn.isOngoing || !sbn.isClearable) return false
        if (sbn.key in LiveLines.lines.value) return false
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.category == Notification.CATEGORY_TRANSPORT || n.category == Notification.CATEGORY_CALL) return false
        if (n.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().contains("MediaStyle")) return false
        if (DeepModeManager.isBlockedApp(sbn.packageName) && DeepModeManager.isActive(context)) return false
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)
        return !title.isNullOrBlank() || !text.isNullOrBlank()
    }

    private fun toJson(context: Context, sbn: StatusBarNotification): JSONObject {
        val n = sbn.notification
        val extras = n.extras
        val messages = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.messages.orEmpty()
        val actions = JSONArray()
        n.actions.orEmpty().forEachIndexed { index, action ->
            if (action.remoteInputs.orEmpty().any { it.allowFreeFormInput }) return@forEachIndexed
            val title = action.title?.toString()?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
            actions.put(JSONObject().put("id", index.toString()).put("title", title))
        }
        val canReply = n.actions.orEmpty().any { action -> action.remoteInputs.orEmpty().any { it.allowFreeFormInput } }
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        return JSONObject()
            .put("key", sbn.key)
            .put("pkg", sbn.packageName)
            .put("appName", label(context, sbn.packageName))
            .put("title", extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            .put("text", text?.toString().orEmpty())
            .put("time", sbn.postTime)
            .put("canReply", canReply)
            .put("actions", actions)
            .put("silent", silent(sbn))
            .put("dndSilenced", dndSilenced(context, sbn))
            .apply {
                if (messages.isNotEmpty()) {
                    put("messages", JSONArray().apply {
                        messages.takeLast(10).forEach { message ->
                            put(
                                JSONObject()
                                    .put("sender", message.person?.name?.toString().orEmpty())
                                    .put("text", message.text?.toString().orEmpty())
                                    .put("time", message.timestamp),
                            )
                        }
                    })
                }
            }
            .let { LinkRichNotifications.enrich(context, sbn, it) }
    }

    private fun silent(sbn: StatusBarNotification): Boolean {
        val ranking = ranking(sbn) ?: return false
        return ranking.importance < NotificationManager.IMPORTANCE_DEFAULT
    }

    /** Do Not Disturb is on and did not let this one through. Without a ranking there is no telling, so false. */
    private fun dndSilenced(context: Context, sbn: StatusBarNotification): Boolean {
        if (!LinkDnd.dndOn(context)) return false
        val ranking = ranking(sbn) ?: return false
        return !ranking.matchesInterruptionFilter()
    }

    private fun ranking(sbn: StatusBarNotification): NotificationListenerService.Ranking? {
        val service = listener.get() ?: return null
        val ranking = NotificationListenerService.Ranking()
        val found = runCatching { service.currentRanking.getRanking(sbn.key, ranking) }.getOrDefault(false)
        return ranking.takeIf { found }
    }

    fun label(context: Context, pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}
