package com.vkpdeveloper.ftw.helper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.finance.SubscriptionReminderScheduler
import com.vkpdeveloper.ftw.habits.HabitReminderScheduler
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: return
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED &&
            intent?.action != Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SubscriptionReminderScheduler.schedule(appContext)
                HabitsRegistry.reload(appContext)
                HabitReminderScheduler.scheduleAll(appContext)
                com.vkpdeveloper.ftw.profiles.ProfileAuto.onBoot(appContext)
                com.vkpdeveloper.ftw.reminders.Reminders.restore(appContext)
                com.vkpdeveloper.ftw.notifications.NotificationBatches.arm(appContext)
            } finally {
                pending.finish()
            }
        }
    }
}
