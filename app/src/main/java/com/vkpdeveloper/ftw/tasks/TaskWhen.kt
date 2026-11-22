package com.vkpdeveloper.ftw.tasks

import java.text.SimpleDateFormat
import java.util.Locale

/** How a task's day and time read on screen: "Tomorrow, 9 pm", "Sun 8 Nov". */
object TaskWhen {

    fun day(date: String, today: String = TaskDay.today()): String = when (TaskDay.daysBetween(today, date)) {
        0 -> "Today"
        1 -> "Tomorrow"
        else -> {
            val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)
            val pattern = if (date.take(4) == today.take(4)) "EEE d MMM" else "EEE d MMM yyyy"
            parsed?.let { SimpleDateFormat(pattern, Locale.getDefault()).format(it) } ?: date
        }
    }

    /** "9 pm", "10:30 am", or "21:00" on a 24-hour phone. */
    fun time(time: String, is24Hour: Boolean): String {
        if (is24Hour) return time
        val hour = time.substringBefore(':').toInt()
        val minute = time.substringAfter(':')
        val suffix = if (hour < 12) "am" else "pm"
        val h = (hour % 12).let { if (it == 0) 12 else it }
        return if (minute == "00") "$h $suffix" else "$h:$minute $suffix"
    }

    fun label(date: String, time: String?, is24Hour: Boolean, today: String = TaskDay.today()): String =
        listOfNotNull(day(date, today), time?.let { time(it, is24Hour) }).joinToString(", ")
}
