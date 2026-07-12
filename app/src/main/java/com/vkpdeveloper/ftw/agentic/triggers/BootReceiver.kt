package com.vkpdeveloper.ftw.agentic.triggers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.agentic.WorkflowEngine
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger
import com.vkpdeveloper.ftw.finance.SubscriptionReminderScheduler
import com.vkpdeveloper.ftw.habits.HabitReminderScheduler
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Manifest-registered for BOOT_COMPLETED. Reloads the registry from disk
 * (process is fresh after reboot), re-arms time triggers, and fires any
 * BootCompleted workflows.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED &&
            intent?.action != Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WorkflowRegistry.reload(ctx)
                TimeWorkflowScheduler.rescheduleAll(ctx)
                SubscriptionReminderScheduler.schedule(ctx)
                HabitsRegistry.reload(ctx)
                HabitReminderScheduler.scheduleAll(ctx)
                WorkflowRegistry.workflowsFor { it.trigger is WorkflowTrigger.BootCompleted }
                    .forEach { WorkflowEngine.run(ctx, it) }
            } finally {
                pending.finish()
            }
        }
    }
}
