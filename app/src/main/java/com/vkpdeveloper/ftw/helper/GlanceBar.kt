package com.vkpdeveloper.ftw.helper

import android.app.AlarmManager
import android.content.Context
import android.os.BatteryManager
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object GlanceBar {

    private const val SEPARATOR = "  ·  "

    fun text(context: Context, todaySpend: Double): String {
        val parts = buildList {
            batteryPart(context)?.let(::add)
            spendPart(todaySpend)?.let(::add)
            alarmPart(context)?.let(::add)
        }
        return parts.joinToString(SEPARATOR)
    }

    private fun batteryPart(context: Context): String? {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (level in 1..100) "$level%" else null
    }

    private fun spendPart(amount: Double): String? {
        if (amount <= 0.0) return null
        val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(amount.toLong())
        return "₹$grouped today"
    }

    private fun alarmPart(context: Context): String? {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        val next = am.nextAlarmClock ?: return null
        val triggerMs = next.triggerTime
        val diffMs = triggerMs - System.currentTimeMillis()
        if (diffMs <= 0) return null
        val pattern = if (diffMs > TimeUnit.HOURS.toMillis(20)) "EEE H:mm" else "H:mm"
        return "alarm ${SimpleDateFormat(pattern, Locale.getDefault()).format(Date(triggerMs))}"
    }
}
