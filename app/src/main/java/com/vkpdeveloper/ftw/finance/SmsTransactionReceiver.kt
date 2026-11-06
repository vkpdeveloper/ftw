package com.vkpdeveloper.ftw.finance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.provider.Settings
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.finance.insights.AiTxnReader
import com.vkpdeveloper.ftw.otp.OtpOnHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsTransactionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        val body = messages.joinToString("") { it.messageBody.orEmpty() }
        val receivedAt = messages.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()
        OtpOnHome.onSms(context, messages.firstOrNull()?.originatingAddress.orEmpty(), body)
        val aiOn = AiGate.isOn(context)
        val transaction = SmsTransactionParser.parse(body, receivedAt)
            ?: if (aiOn) SmsTransactionParser.parseGeneric(body, receivedAt) else null
        if (transaction != null) {
            addPending(context, transaction)
            return
        }
        // Rules couldn't read it: with AI allowed to use money, the model may (checked by code).
        if (!aiOn || !AiTxnReader.looksLikeMoney(body)) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AiTxnReader.read(context.applicationContext, body, receivedAt)?.let { addPending(context, it) }
            } finally {
                pending.finish()
            }
        }
    }

    private fun addPending(context: Context, transaction: PendingMoneyTransaction) {
        MoneyLogRepository(context.applicationContext).addPending(transaction)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)) {
            context.applicationContext.startService(
                Intent(context.applicationContext, MoneyLogOverlayService::class.java)
            )
        }
    }
}
