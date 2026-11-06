package com.vkpdeveloper.ftw.otp

import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.provider.Telephony
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A code on home and when its SMS arrived, in wall-clock millis. */
data class HomeOtp(val otp: Otp, val receivedAt: Long) {
    val hidesAt: Long get() = receivedAt + SHOW_FOR_MS

    /** False once the time is up, and when the clock reads earlier than the arrival. */
    fun isLive(now: Long): Boolean = now in receivedAt until hidesAt

    companion object {
        const val SHOW_FOR_MS = 10 * 60 * 1000L
    }
}

/** Who sent an SMS and what it says, as the SMS app's notification shows it. */
data class SmsInNotification(val sender: String, val body: String, val sentAt: Long)

/**
 * The newest code from SMS, for home. Held in memory and in a small prefs file
 * of its own (code, brand and arrival time, never the message), so a restart
 * inside the ten minutes still shows it. Its own file keeps it out of Drive
 * backups, which copy the main prefs file whole.
 */
object OtpOnHome {
    private const val FILE = "otp_on_home"
    private const val CODE = "code"
    private const val BRAND = "brand"
    private const val RECEIVED_AT = "received_at"

    /** Key of ClipDescription.EXTRA_IS_SENSITIVE, which is only named from API 33. */
    private const val IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    private val state = MutableStateFlow<HomeOtp?>(null)
    private var loaded = false

    fun current(context: Context): StateFlow<HomeOtp?> {
        load(context)
        return state
    }

    /** Runs for every SMS. The body is only read here, never kept. */
    fun onSms(context: Context, sender: String, body: String) {
        if (!Prefs(context).glanceShowCodes) return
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
        if (!Prefs(context).glanceShowCodes) return
        if (sbn.packageName != Telephony.Sms.getDefaultSmsPackage(context)) return
        val sms = codeIn(sbn.notification) ?: return
        // With AI on, a message that looks like a scam never takes the home line (N25).
        if (com.vkpdeveloper.ftw.ai.AiGate.isOn(context) &&
            com.vkpdeveloper.ftw.notifications.ScamCheck.reason(sms.sender, sms.body) != null
        ) return
        onMessage(context, sms.sender, sms.body, minOf(sms.sentAt, System.currentTimeMillis()))
    }

    /** The newest message with a code in an SMS app's notification, or null when none has one. */
    fun codeIn(notification: Notification): SmsInNotification? =
        messagesIn(notification).lastOrNull { OtpParser.parse(it.sender, it.body) != null }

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
        val home = HomeOtp(otp, receivedAt)
        if (!home.isLive(now)) return
        val held = state.value?.takeIf { it.isLive(now) }
        if (held != null && (held.otp.code == otp.code || receivedAt <= held.receivedAt)) return
        file(context).edit {
            putString(CODE, otp.code)
            putString(BRAND, otp.brand)
            putLong(RECEIVED_AT, home.receivedAt)
        }
        state.value = home
        OtpOverApps.show(context, home)
    }

    /** Drops the code once its time is up, or straight away when the setting is off. */
    fun refresh(context: Context) {
        load(context)
        val home = state.value ?: return
        if (!home.isLive(System.currentTimeMillis()) || !Prefs(context).glanceShowCodes) clear(context)
    }

    fun clear(context: Context) {
        file(context).edit { clear() }
        state.value = null
        OtpOverApps.hide()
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
        val home = HomeOtp(Otp(code, file.getString(BRAND, null)), file.getLong(RECEIVED_AT, 0))
        if (home.isLive(System.currentTimeMillis())) state.value = home else file.edit { clear() }
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
