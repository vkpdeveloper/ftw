package com.vkpdeveloper.ftw.habits

import android.content.Context
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage

/**
 * The 7th, 30th and 100th day a habit is done get one quiet toast,
 * "Read · 30 days". Nothing more.
 */
object HabitMilestones {

    val DAYS = listOf(7, 30, 100)

    /** Marked once per habit and milestone while the app runs, so undoing and redoing a tap doesn't repeat it. */
    private val shown = mutableSetOf<String>()

    /** The milestone a tap just reached: the day count when it is one, else null. */
    fun reached(wasDoneToday: Boolean, after: HabitDisplayState?): Int? {
        if (wasDoneToday || after == null || !after.isDoneToday) return null
        return after.doneDays.takeIf { it in DAYS }
    }

    /** Shows the toast for a tap on [name] that reached a milestone. */
    fun celebrate(context: Context, habitId: String, name: String, wasDoneToday: Boolean, after: HabitDisplayState?) {
        val days = reached(wasDoneToday, after) ?: return
        val first = synchronized(shown) { shown.add("$habitId:$days") }
        if (first) FtwToast.show(context, ToastMessage(text = "$name · ", bold = "$days days"))
    }
}
