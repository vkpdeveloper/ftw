package com.vkpdeveloper.ftw.helper

import android.app.AlarmManager
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object GlanceBar {

    private const val SEPARATOR = "  ·  "

    private data class Part(val iconRes: Int?, val text: String)

    fun build(
        context: Context,
        todaySpend: Double,
        todaySteps: Long? = null,
        iconSizePx: Float,
    ): CharSequence {
        val prefs = Prefs(context)
        val parts = mutableListOf<Part>()
        if (prefs.glanceShowBattery) batteryPart(context)?.let(parts::add)
        if (prefs.glanceShowSteps) stepsPart(todaySteps)?.let(parts::add)
        if (prefs.glanceShowSpend) spendPart(todaySpend)?.let(parts::add)
        if (prefs.glanceShowAlarm) alarmPart(context)?.let(parts::add)
        if (parts.isEmpty()) return ""

        val builder = SpannableStringBuilder()
        parts.forEachIndexed { index, part ->
            if (index > 0) builder.append(SEPARATOR)
            if (part.iconRes != null) {
                val drawable: Drawable? = ContextCompat.getDrawable(context, part.iconRes)
                if (drawable != null) {
                    val size = iconSizePx.toInt().coerceAtLeast(1)
                    drawable.setBounds(0, 0, size, size)
                    val start = builder.length
                    builder.append(" ")
                    builder.setSpan(
                        ImageSpan(drawable, ImageSpan.ALIGN_BASELINE),
                        start,
                        start + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    builder.append(" ")
                }
            }
            builder.append(part.text)
        }
        return builder
    }

    private fun batteryPart(context: Context): Part? {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level !in 1..100) return null
        return Part(iconRes = R.drawable.ic_battery, text = "$level%")
    }

    private fun spendPart(amount: Double): Part? {
        if (amount <= 0.0) return null
        val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(amount.toLong())
        return Part(iconRes = null, text = "₹$grouped")
    }

    private fun stepsPart(steps: Long?): Part? {
        if (steps == null || steps <= 0L) return null
        val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(steps)
        return Part(iconRes = R.drawable.ic_steps, text = grouped)
    }

    private fun alarmPart(context: Context): Part? {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        val next = am.nextAlarmClock ?: return null
        val triggerMs = next.triggerTime
        val diffMs = triggerMs - System.currentTimeMillis()
        if (diffMs <= 0) return null
        val pattern = if (diffMs > TimeUnit.HOURS.toMillis(20)) "EEE H:mm" else "H:mm"
        val time = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(triggerMs))
        return Part(iconRes = R.drawable.ic_alarm, text = time)
    }
}
