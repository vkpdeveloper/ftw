package com.vkpdeveloper.ftw.notifications.history

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.otp.OtpParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.MessageDigest

/**
 * Recent notification text kept on the phone for AI (N04): digests, "waiting
 * on you", catch-up and replies read from here, because Android only keeps
 * what is still showing. Fed by the app's one listener. Records only while
 * AI may use notifications and history is on, and never codes, App lock
 * apps or apps the user left out.
 *
 * Live notifications (reply action, open intent) stay in memory only.
 */
object NotificationHistory {
    /** What FTW needs to reply to or open a notification that is still showing. */
    data class Live(
        val key: String,
        val pkg: String,
        val conversation: String,
        val isMessage: Boolean,
        val isGroup: Boolean,
        val postedAt: Long,
        val lastSender: String,
        val lastText: String,
        val reply: Notification.Action?,
        val open: PendingIntent?,
        val shortcutId: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableLive = MutableStateFlow<Map<String, Live>>(emptyMap())
    val live: StateFlow<Map<String, Live>> = mutableLive.asStateFlow()

    @Volatile private var lastPrune = 0L

    fun isRecording(context: Context): Boolean =
        ActionsSettings(context).config.historyDays > 0 && AiGate.allows(context, AiScope.NOTIFICATIONS)

    /**
     * What the shade shows is tracked in memory whatever the setting, so the
     * home digest has it the moment the user turns history on. Only
     * [isRecording] writes anything to disk.
     */
    fun onConnected(context: Context, active: Array<StatusBarNotification>?) {
        active.orEmpty().forEach { onPosted(context, it) }
    }

    fun onPosted(context: Context, sbn: StatusBarNotification) {
        if (sbn.packageName == context.packageName) return
        val settings = ActionsSettings(context).config
        if (sbn.packageName in settings.historyExcluded) return
        val prefs = Prefs(context)
        if (prefs.appLockEnabled && sbn.packageName in prefs.appLockPackages) return
        val notes = notesOf(sbn.packageName, sbn.key, sbn.notification)
        if (notes.isEmpty()) return
        val last = notes.last()
        mutableLive.update {
            it + (sbn.key to Live(
                key = sbn.key,
                pkg = sbn.packageName,
                conversation = last.conversation,
                isMessage = last.isMessage,
                isGroup = last.isGroup,
                postedAt = sbn.postTime,
                lastSender = last.sender,
                lastText = last.text,
                reply = replyAction(sbn.notification),
                open = sbn.notification.contentIntent,
                shortcutId = last.shortcutId,
            ))
        }
        if (!isRecording(context)) return
        val appContext = context.applicationContext
        scope.launch {
            val dao = HistoryDatabase.get(appContext).dao()
            dao.insert(notes)
            val now = System.currentTimeMillis()
            if (now - lastPrune > PRUNE_EVERY_MS) {
                lastPrune = now
                dao.pruneBefore(now - settings.historyDays * DAY_MS)
            }
        }
    }

    fun onRemoved(sbn: StatusBarNotification) {
        mutableLive.update { it - sbn.key }
    }

    fun onDisconnected() {
        mutableLive.value = emptyMap()
    }

    suspend fun recent(context: Context, sinceMs: Long, limit: Int = 300): List<HistoryNote> =
        HistoryDatabase.get(context).dao().since(sinceMs, limit)

    suspend fun conversation(context: Context, pkg: String, conversation: String, sinceMs: Long, limit: Int = 120) =
        HistoryDatabase.get(context).dao().conversation(pkg, conversation, sinceMs, limit)

    suspend fun clear(context: Context) = HistoryDatabase.get(context).dao().clear()

    suspend fun forgetApp(context: Context, pkg: String) = HistoryDatabase.get(context).dao().deletePackage(pkg)

    suspend fun count(context: Context) = HistoryDatabase.get(context).dao().count()

    /**
     * The lines one notification shows, oldest first. A chat gives one per
     * message; anything else its title and text. Summaries, ongoing ones
     * (music, downloads) and any line with a code give nothing.
     */
    internal fun notesOf(pkg: String, key: String, notification: Notification): List<HistoryNote> {
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return emptyList()
        if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return emptyList()
        if (notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return emptyList()
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val category = notification.category.orEmpty()
        val shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.shortcutId.orEmpty() else ""
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val lines = if (style != null && style.messages.isNotEmpty()) {
            val group = style.isGroupConversation
            val conversation = style.conversationTitle?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: title
            style.messages.mapNotNull { message ->
                val text = message.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) return@mapNotNull null
                // No person, or the style's own user, is the user writing.
                val name = message.person?.name?.toString()?.trim()
                val sender = if (name == null || name == style.user.name?.toString()?.trim()) ME else name
                Line(conversation, sender, text, message.timestamp, true, group)
            }
        } else {
            val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString()?.trim().orEmpty()
            if (text.isEmpty() && title.isEmpty()) emptyList()
            else listOf(Line(title, "", text, notification.`when`, category == Notification.CATEGORY_MESSAGE, false))
        }
        return lines
            .filter { line ->
                val body = "${line.conversation} ${line.text}"
                OtpParser.parse(line.sender.ifBlank { line.conversation }, body) == null &&
                    SmsTransactionParser.parse(body, line.postedAt) == null
            }
            .map { line ->
                // A chat message is one row however often its chat re-posts;
                // anything else is one row per notification and text.
                val identity = if (line.isMessage) "${line.postedAt}" else key
                HistoryNote(
                    pkg = pkg,
                    conversation = line.conversation.take(120),
                    sender = line.sender.take(80),
                    text = line.text.take(MAX_TEXT),
                    postedAt = line.postedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
                    isMessage = line.isMessage,
                    isGroup = line.isGroup,
                    category = category,
                    key = key,
                    shortcutId = shortcutId,
                    hash = sha1("$pkg|${line.conversation}|${line.sender}|${line.text}|$identity"),
                )
            }
    }

    /** The action that takes typed text, when the app offers one. */
    private fun replyAction(notification: Notification): Notification.Action? =
        notification.actions?.firstOrNull { action -> action.remoteInputs?.any { it.allowFreeFormInput } == true }

    private data class Line(
        val conversation: String,
        val sender: String,
        val text: String,
        val postedAt: Long,
        val isMessage: Boolean,
        val isGroup: Boolean,
    )

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Sender of the user's own messages. */
    const val ME = "You"

    private const val MAX_TEXT = 2000
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val PRUNE_EVERY_MS = 60 * 60 * 1000L
}
