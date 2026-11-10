package com.vkpdeveloper.ftw.link.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import org.json.JSONObject

/**
 * New messages go to the launcher while it is listening. The phone's SMS app
 * stores the message a moment after this broadcast, so the stored row (with
 * its id and thread) is looked up shortly after; if it never shows up the
 * message still goes out without them.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION || !SmsStore.ready(context)) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return
        val address = parts.first().displayOriginatingAddress.orEmpty()
        val body = parts.joinToString("") { it.displayMessageBody.orEmpty() }
        val time = parts.first().timestampMillis
        val app = context.applicationContext
        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        var tries = 0
        fun attempt() {
            val stored = runCatching { SmsStore.find(app, address, body, time) }.getOrNull()
            if (stored != null || ++tries >= 4) {
                SmsLinkService.deliver(
                    stored ?: JSONObject()
                        .put("id", "")
                        .put("threadId", 0)
                        .put("address", address)
                        .put("body", body)
                        .put("time", time)
                        .put("out", false),
                )
                pending.finish()
            } else {
                handler.postDelayed(::attempt, 1_500)
            }
        }
        handler.postDelayed(::attempt, 1_000)
    }
}
