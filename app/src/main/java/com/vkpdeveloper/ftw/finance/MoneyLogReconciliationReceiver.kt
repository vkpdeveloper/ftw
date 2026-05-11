package com.vkpdeveloper.ftw.finance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

class MoneyLogReconciliationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        MoneyLogScheduler.scheduleNightlyReconciliation(context.applicationContext)
        val added = MoneyLogRepository(context.applicationContext).enqueueNightlyReconciliationIfNeeded()
        if (added && (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context))) {
            context.applicationContext.startService(
                Intent(context.applicationContext, MoneyLogOverlayService::class.java)
            )
        }
    }
}
