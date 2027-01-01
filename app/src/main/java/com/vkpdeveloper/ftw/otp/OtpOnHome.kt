package com.vkpdeveloper.ftw.otp

import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/** A code, when its SMS arrived and when it went up on screen, in wall-clock millis. */
data class HomeOtp(val otp: Otp, val receivedAt: Long, val shownAt: Long = receivedAt) {
    val hidesAt: Long get() = shownAt + SHOW_FOR_MS

    /** On screen for [SHOW_FOR_MS]; false too when the clock reads earlier than the showing. */
    fun isLive(now: Long): Boolean = now in shownAt until hidesAt

    /** Whether the SMS is recent enough to show, and to hold back older or repeated codes. */
    fun isNew(now: Long): Boolean = now in receivedAt until receivedAt + NEW_FOR_MS

    companion object {
        /** Long enough to read and copy the code, short enough not to sit over the screen. */
        const val SHOW_FOR_MS = 8_000L
        const val NEW_FOR_MS = 10 * 60 * 1000L
    }
}

/** Who sent an SMS and what it says, as the SMS app's notification shows it. */
data class SmsInNotification(val sender: String, val body: String, val sentAt: Long)

/**
 * The newest code from SMS, on home and over apps for a few seconds. The last
 * code stays in memory and in a small prefs file of its own (code, brand and
 * times, never the message) for ten minutes, so an older or repeated code
 * never shows after it, even after a restart. Its own file keeps it out of
 * Drive backups, which copy the main prefs file whole.
 */
object OtpOnHome {
    private const val FILE = "otp_on_home"
    private const val CODE = "code"
    private const val BRAND = "brand"
    private const val RECEIVED_AT = "received_at"
    private const val SHOWN_AT = "shown_at"

    /** Key of ClipDescription.EXTRA_IS_SENSITIVE, which is only named from API 33. */
    private const val IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /** The code on screen, null once it hides. */
    private val state = MutableStateFlow<HomeOtp?>(null)

    /** The last code shown, kept after it hides so older or repeated codes stay away. */
    private var latest: HomeOtp? = null
    private var loaded = false

    fun current(context: Context): StateFlow<HomeOtp?> {
        load(context)
        return state
    }

    /** Runs for every SMS. The body is only read here, never kept. */
    fun onSms(context: Context, sender: String, body: String) {
        if (!wanted(context)) return
        onMessage(context, sender, body, System.currentTimeMillis())
    }

    /**
     * Android 16 QPR2 and later hold SMS_RECEIVED back from every app but the
     * SMS app for three hours when a message carries an SMS Retriever hash,
     * which most login codes do. The SMS app's notification still comes at
     * once, so with notification access the code is read from there too.
     * Android can hide a code from notification listeners; then nothing shows.
     */
    fun onNotification(context: Context, sbn: StatusBarNotification) {
        if (!wanted(context)) return
        if (sbn.packageName != DefaultSmsApp.get(context)) return
        val sms = recentCodeIn(sbn.notification, System.currentTimeMillis()) ?: return
        onMessage(context, sms.sender, sms.body, minOf(sms.sentAt, System.currentTimeMillis()))
    }

    /** Codes show on home when the setting is on, and go to connected computers either way. */
    private fun wanted(context: Context): Boolean = Prefs(context).glanceShowCodes || Link.hasReady

    /** The newest message with a code in an SMS app's notification, or null when none has one. */
    fun codeIn(notification: Notification): SmsInNotification? =
        messagesIn(notification).lastOrNull { OtpParser.parse(it.sender, it.body) != null }

    /**
     * As [codeIn], without searching the older messages [onMessage] would turn
     * away anyway. Only those before the first recent one are left out, so a
     * message listed out of order never makes this find another code.
     */
    internal fun recentCodeIn(notification: Notification, now: Long): SmsInNotification? =
        messagesIn(notification)
            .dropWhile { it.sentAt <= now - HomeOtp.NEW_FOR_MS }
            .lastOrNull { OtpParser.parse(it.sender, it.body) != null }

    /** The messages an SMS app's notification shows, oldest first. None for a summary or one without text. */
    fun messagesIn(notification: Notification): List<SmsInNotification> {
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return emptyList()
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val messages = NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification)
            ?.messages.orEmpty()
            .mapNotNull { message ->
                message.text?.let { SmsInNotification(message.person?.name?.toString() ?: title, it.toString(), message.timestamp) }
            }
        if (messages.isNotEmpty()) return messages
        val text = extras.getCharSequence(Notification.EXTRA_TEXT) ?: return emptyList()
        return listOf(SmsInNotification(title, text.toString(), notification.`when`))
    }

    /**
     * The newest code wins, once. The same code comes from the SMS and from its
     * notification, and a new message makes the SMS app re-post its older
     * conversations, codes and all; none of those may replace or repeat it.
     */
    internal fun onMessage(context: Context, sender: String, body: String, receivedAt: Long) {
        val otp = OtpParser.parse(sender, body) ?: return
        load(context)
        val now = System.currentTimeMillis()
        val home = HomeOtp(otp, receivedAt, shownAt = now)
        if (!home.isNew(now)) return
        val held = latest?.takeIf { it.isNew(now) }
        if (held != null && (held.otp.code == otp.code || receivedAt <= held.receivedAt)) return
        file(context).edit {
            putString(CODE, otp.code)
            putString(BRAND, otp.brand)
            putLong(RECEIVED_AT, home.receivedAt)
            putLong(SHOWN_AT, home.shownAt)
        }
        latest = home
        Link.broadcast(
            JSONObject().put("t", "otp").put("code", otp.code).put("appName", otp.brand?.takeIf { it.isNotBlank() } ?: sender).put("time", receivedAt),
        )
        if (!Prefs(context).glanceShowCodes) return
        state.value = home
        OtpOverApps.show(context, home)
    }

    /** Hides the code once its time is up, and drops it straight away when the setting is off. */
    fun refresh(context: Context) {
        load(context)
        val home = state.value ?: return
        when {
            !Prefs(context).glanceShowCodes -> clear(context)
            !home.isLive(System.currentTimeMillis()) -> dismiss()
        }
    }

    /** Takes the code off screen, on home and over apps. */
    fun dismiss() {
        state.value = null
        OtpOverApps.hide()
    }

    fun clear(context: Context) {
        file(context).edit { clear() }
        latest = null
        dismiss()
    }

    fun copy(context: Context, otp: Otp) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Code", otp.copyText)
        // Android 13+ hides sensitive clips from previews and keyboard suggestions.
        // FTW's own clipboard history skips them too.
        clip.description.extras = PersistableBundle().apply { putBoolean(IS_SENSITIVE, true) }
        clipboard.setPrimaryClip(clip)
        // Android 13+ confirms copies itself, and a toast would cover the code line.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            FtwToast.show(context, ToastMessage("Copied"))
        }
    }

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val file = file(context)
        val code = file.getString(CODE, null) ?: return
        val receivedAt = file.getLong(RECEIVED_AT, 0)
        val home = HomeOtp(Otp(code, file.getString(BRAND, null)), receivedAt, file.getLong(SHOWN_AT, receivedAt))
        val now = System.currentTimeMillis()
        if (!home.isNew(now)) {
            file.edit { clear() }
            return
        }
        latest = home
        if (home.isLive(now)) state.value = home
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
