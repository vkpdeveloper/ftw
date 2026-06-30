package com.vkpdeveloper.ftw.helper

import android.app.AlarmManager
import android.content.Context
import android.os.BatteryManager
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GlancePart(val iconRes: Int?, val text: String)

object GlanceBar {

    fun buildParts(
        context: Context,
        todaySpend: Double,
        todaySteps: Long? = null,
    ): List<GlancePart> {
        val prefs = Prefs(context)
        val order = prefs.glanceItemOrder.split(",").map { it.trim() }
        val parts = mutableListOf<GlancePart>()
        for (key in order) {
            when (key) {
                "battery" -> if (prefs.glanceShowBattery) batteryPart(context)?.let(parts::add)
                "spend" -> if (prefs.glanceShowSpend) spendPart(todaySpend)?.let(parts::add)
                "alarm" -> if (prefs.glanceShowAlarm) alarmPart(context)?.let(parts::add)
                "steps" -> if (prefs.glanceShowSteps) stepsPart(todaySteps)?.let(parts::add)
            }
        }
        return parts
    }

    private fun batteryPart(context: Context): GlancePart? {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level !in 1..100) return null
        return GlancePart(iconRes = R.drawable.ic_battery, text = "$level%")
    }

    private fun spendPart(amount: Double): GlancePart? {
        if (amount <= 0.0) return null
        val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(amount.toLong())
        return GlancePart(iconRes = null, text = "${com.vkpdeveloper.ftw.finance.CurrencyController.selected.symbol}$grouped")
    }

    private fun stepsPart(steps: Long?): GlancePart? {
        if (steps == null || steps <= 0L) return null
        val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(steps)
        return GlancePart(iconRes = R.drawable.ic_steps, text = grouped)
    }

    private fun alarmPart(context: Context): GlancePart? {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        val next = am.nextAlarmClock ?: return null
        val triggerMs = next.triggerTime
        val diffMs = triggerMs - System.currentTimeMillis()
        if (diffMs <= 0) return null
        val pattern = if (diffMs > TimeUnit.HOURS.toMillis(20)) "EEE H:mm" else "H:mm"
        val time = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(triggerMs))
        return GlancePart(iconRes = R.drawable.ic_alarm, text = time)
    }
}
