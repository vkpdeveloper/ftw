package com.vkpdeveloper.ftw.finance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.provider.Settings
import com.vkpdeveloper.ftw.link.LinkSms
import com.vkpdeveloper.ftw.otp.OtpOnHome

class SmsTransactionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        val body = messages.joinToString("") { it.messageBody.orEmpty() }
        val receivedAt = messages.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()
        OtpOnHome.onSms(context, messages.firstOrNull()?.originatingAddress.orEmpty(), body)
        // Computers: the new text, while one is connected and its Text messages switch is on.
        runCatching { LinkSms.onReceived(context, messages, this) }
        val transaction = SmsTransactionParser.parse(body, receivedAt) ?: return

        MoneyLogRepository(context.applicationContext).addPending(transaction)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)) {
            context.applicationContext.startService(
                Intent(context.applicationContext, MoneyLogOverlayService::class.java)
            )
        }
    }
}
