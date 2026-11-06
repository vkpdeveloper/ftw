package com.vkpdeveloper.ftw.calls

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.homeline.LiveNote
import com.vkpdeveloper.ftw.homeline.LiveNotes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** One text message, as the lookup needs it. */
data class TextMessage(val address: String, val body: String, val date: Long)

/**
 * N93: a clue about an unknown caller, from texts and live notifications on
 * the phone. Nothing leaves the phone and nothing is stored. Only numbers
 * Android hands to the screening service are looked up, which excludes contacts.
 */
object CallerClues {
    private const val FROM_WINDOW = 30L * 24 * 3_600_000
    private const val MENTION_WINDOW = 7L * 24 * 3_600_000

    fun digits(number: String): String = number.filter(Char::isDigit).takeLast(10)

    fun line(number: String, texts: List<TextMessage>, live: List<LiveNote>, now: Long, app: (String) -> String): String? {
        val tail = digits(number).takeIf { it.length >= 7 } ?: return null
        live.filter { tail in it.title.filter(Char::isDigit) || tail in it.text.filter(Char::isDigit) }
            .maxByOrNull { it.postTime }
            ?.let { return "In a ${app(it.packageName)} notification: ${clip(it.text.ifBlank { it.title })}" }
        texts.filter { now - it.date < MENTION_WINDOW && tail in it.body.filter(Char::isDigit) && digits(it.address) != tail }
            .maxByOrNull { it.date }
            ?.let { return "In a text from ${sender(it.address)} ${day(it.date, now)}: ${clip(it.body)}" }
        texts.filter { now - it.date < FROM_WINDOW && digits(it.address) == tail }
            .maxByOrNull { it.date }
            ?.let { return "Texted you ${day(it.date, now)}: ${clip(it.body)}" }
        return null
    }

    /** "VM-AMAZON-S" reads as "AMAZON"; plain numbers stay as they are. */
    fun sender(address: String): String {
        if (address.any(Char::isLetter)) {
            return address.split('-').filter { it.length > 2 }.maxByOrNull { it.length } ?: address
        }
        return address
    }

    private fun clip(text: String) = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 70) it.take(67).trimEnd() + "..." else it }

    private fun day(at: Long, now: Long): String {
        val format = SimpleDateFormat("yyyyMMdd", Locale.US)
        val days = (now / 86_400_000) - (at / 86_400_000)
        return when {
            format.format(Date(at)) == format.format(Date(now)) -> "today"
            days <= 1 -> "yesterday"
            else -> "on " + SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(at))
        }
    }
}

object CallerHints {
    private const val CHANNEL = "caller_hints"
    private const val NOTIFICATION_ID = 0xCA11

    fun roleHeld(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roles = context.getSystemService(RoleManager::class.java) ?: return false
        return roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    fun texts(context: Context, number: String, now: Long): List<TextMessage> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val tail = CallerClues.digits(number)
        val since = now - 30L * 24 * 3_600_000
        return runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} > ? AND (${Telephony.Sms.ADDRESS} LIKE ? OR ${Telephony.Sms.BODY} LIKE ?)",
                // Last 4 digits only: texts often space the number ("98765 43210"); [CallerClues] matches exactly.
                arrayOf(since.toString(), "%$tail", "%${tail.takeLast(4)}%"),
                "${Telephony.Sms.DATE} DESC LIMIT 200",
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(TextMessage(cursor.getString(0).orEmpty(), cursor.getString(1).orEmpty(), cursor.getLong(2)))
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    fun show(context: Context, line: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Who is calling", NotificationManager.IMPORTANCE_HIGH))
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Unknown caller")
            .setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(90_000)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }
}

/** Never blocks or silences a call: it answers "allow" at once, then looks for a clue. */
class CallerHintService : CallScreeningService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onScreenCall(details: Call.Details) {
        respondToCall(details, CallResponse.Builder().build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && details.callDirection != Call.Details.DIRECTION_INCOMING) return
        val number = details.handle?.schemeSpecificPart ?: return
        val context = applicationContext
        if (!AiGate.isOn(context) || !Prefs(context).lifeConfig.callerHints) return
        scope.launch {
            val now = System.currentTimeMillis()
            val line = CallerClues.line(number, CallerHints.texts(context, number, now), LiveNotes.all(), now) { pkg ->
                runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }
                    .getOrDefault("app")
            } ?: return@launch
            CallerHints.show(context, line)
        }
    }
}
