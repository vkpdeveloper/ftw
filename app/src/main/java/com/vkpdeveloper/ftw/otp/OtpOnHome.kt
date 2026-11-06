package com.vkpdeveloper.ftw.otp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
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
        val otp = OtpParser.parse(sender, body) ?: return
        val home = HomeOtp(otp, System.currentTimeMillis())
        file(context).edit {
            putString(CODE, otp.code)
            putString(BRAND, otp.brand)
            putLong(RECEIVED_AT, home.receivedAt)
        }
        loaded = true
        state.value = home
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
