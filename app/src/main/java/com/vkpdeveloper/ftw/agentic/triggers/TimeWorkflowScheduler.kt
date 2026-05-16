package com.vkpdeveloper.ftw.agentic.triggers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.vkpdeveloper.ftw.agentic.WorkflowEngine
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger
import java.util.Calendar

/**
 * Wall-clock scheduler for [WorkflowTrigger.TimeOfDay] workflows.
 *
 * Uses [AlarmManager.setAndAllowWhileIdle] (or `setExactAndAllowWhileIdle`
 * when we already hold the permission) so triggers fire reliably during
 * Doze. Each fire reschedules the next occurrence — there is no
 * `setRepeating` because exact repeats aren't available on M+.
 *
 * Call [rescheduleAll] on:
 *  - app start (covers fresh installs / reboot)
 *  - workflow save (covers added/removed time triggers)
 */
object TimeWorkflowScheduler {

    private const val TAG = "TimeWorkflowScheduler"
    private const val ACTION_FIRE = "com.vkpdeveloper.ftw.AGENTIC_TIME_FIRE"
    private const val EXTRA_WORKFLOW_ID = "workflow_id"

    fun rescheduleAll(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        WorkflowRegistry.snapshot()
            .filter { it.enabled && it.trigger is WorkflowTrigger.TimeOfDay }
            .forEach { scheduleNext(context, am, it.id, it.trigger as WorkflowTrigger.TimeOfDay) }
    }

    fun cancel(context: Context, workflowId: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pendingIntent(context, workflowId, mutable = false, create = false) ?: return)
    }

    private fun scheduleNext(
        context: Context,
        am: AlarmManager,
        workflowId: String,
        trigger: WorkflowTrigger.TimeOfDay,
    ) {
        val nextMillis = nextFireTime(trigger) ?: return
        val pi = pendingIntent(context, workflowId, mutable = false, create = true) ?: return
        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextMillis, pi)
            }
            Log.d(TAG, "Scheduled $workflowId at $nextMillis")
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextMillis, pi)
        }
    }

    private fun nextFireTime(trigger: WorkflowTrigger.TimeOfDay): Long? {
        val now = Calendar.getInstance()
        val candidate = Calendar.getInstance().apply {
            timeInMillis = now.timeInMillis
            set(Calendar.HOUR_OF_DAY, trigger.minuteOfDay / 60)
            set(Calendar.MINUTE, trigger.minuteOfDay % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (candidate.timeInMillis <= now.timeInMillis) candidate.add(Calendar.DAY_OF_YEAR, 1)
        // Step forward up to 7 days to find the first matching weekday.
        repeat(8) {
            if (matchesDay(candidate, trigger.daysMask)) return candidate.timeInMillis
            candidate.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    private fun matchesDay(cal: Calendar, mask: Int): Boolean {
        if (mask == 0) return true
        // Mon=1, Tue=2, … Sun=64. Calendar.DAY_OF_WEEK: SUN=1 … SAT=7.
        val bit = when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 1
            Calendar.TUESDAY -> 2
            Calendar.WEDNESDAY -> 4
            Calendar.THURSDAY -> 8
            Calendar.FRIDAY -> 16
            Calendar.SATURDAY -> 32
            Calendar.SUNDAY -> 64
            else -> 0
        }
        return (mask and bit) != 0
    }

    private fun pendingIntent(
        context: Context,
        workflowId: String,
        mutable: Boolean,
        create: Boolean,
    ): PendingIntent? {
        val intent = Intent(context, FireReceiver::class.java).apply {
            action = ACTION_FIRE
            putExtra(EXTRA_WORKFLOW_ID, workflowId)
        }
        var flags = if (mutable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        } else {
            PendingIntent.FLAG_IMMUTABLE
        }
        if (!create) flags = flags or PendingIntent.FLAG_NO_CREATE
        flags = flags or PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(context, workflowId.hashCode(), intent, flags)
    }

    class FireReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = context ?: return
            val id = intent?.getStringExtra(EXTRA_WORKFLOW_ID) ?: return
            val wf = WorkflowRegistry.byId(ctx, id)
            if (wf != null && wf.enabled && wf.trigger is WorkflowTrigger.TimeOfDay) {
                WorkflowEngine.run(ctx, wf)
                // Re-arm next occurrence.
                val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                scheduleNext(ctx, am, wf.id, wf.trigger as WorkflowTrigger.TimeOfDay)
            }
        }
    }
}
