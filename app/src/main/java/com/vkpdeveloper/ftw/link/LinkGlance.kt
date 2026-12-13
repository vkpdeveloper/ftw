package com.vkpdeveloper.ftw.link

import android.app.AlarmManager
import android.content.Context
import android.os.BatteryManager
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.HealthSteps
import com.vkpdeveloper.ftw.helper.usageStats.EventLogWrapper
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * `device.glance`: the few numbers the computer's bar shows as answers
 * without asking Ponshi (the next alarm, today's steps and screen time),
 * read the way Ponshi's get_device_glance reads them. A field the phone
 * can't read now is left out, never sent as zero. It goes with Battery,
 * ringer, volume and Find my phone; screen time also needs that computer's
 * Screen time access and the phone's Screen time switch.
 */
object LinkGlance {
    const val FEATURE = "glance"

    /** Health Connect can be slow to wake; the bar would rather go without steps. */
    private const val STEPS_MS = 1_500L

    suspend fun read(context: Context, connection: LinkConnection): JSONObject {
        val glance = JSONObject()
        nextAlarm(context)?.let { glance.put("nextAlarm", it) }
        battery(context)?.let { (percent, charging) ->
            glance.put("battery", percent).put("charging", charging)
        }
        glance.put("deep", DeepModeManager.isActive(context))
        if (LinkFeatures.screenTime(context) && LinkPermissions.allows(context, connection.fingerprint, "screentime.days")) {
            screenTimeToday(context)?.let { glance.put("screenTimeMinutes", it) }
        }
        steps(context)?.let { glance.put("steps", it) }
        return glance
    }

    private fun nextAlarm(context: Context): Long? = runCatching {
        context.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime
    }.getOrNull()?.takeIf { it > System.currentTimeMillis() }

    private fun battery(context: Context): Pair<Int, Boolean>? {
        val manager = context.getSystemService(BatteryManager::class.java) ?: return null
        val percent = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: return null
        return percent to manager.isCharging
    }

    /** Today's minutes, summed the way `screentime.days` sums its apps, so the two agree. */
    private fun screenTimeToday(context: Context): Long? = runCatching {
        val byApp = HashMap<String, Long>()
        EventLogWrapper(context).getForegroundStatsByRelativeDay(0).forEach { stat ->
            if (stat.packageName == context.packageName) return@forEach
            byApp[stat.packageName] = (byApp[stat.packageName] ?: 0L) + (stat.endTime - stat.beginTime)
        }
        byApp.values.sumOf { it / 60_000L }
    }.getOrNull()

    private suspend fun steps(context: Context): Long? = withTimeoutOrNull(STEPS_MS) {
        try {
            HealthSteps.readTodaySteps(context)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }
}
