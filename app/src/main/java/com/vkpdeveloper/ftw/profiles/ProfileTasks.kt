package com.vkpdeveloper.ftw.profiles

import android.content.Context
import com.vkpdeveloper.ftw.tasks.TaskItem

/** Which tasks belong to which profile. Tasks of Personal carry no profile. */
object ProfileTasks {

    fun owner(context: Context): String? = ProfileStore.activeId(context).takeIf { it != Profile.PERSONAL_ID }

    /** Active rows of [owner], in stored order. */
    fun owned(tasks: List<TaskItem>, owner: String?): List<TaskItem> =
        tasks.filter { it.isActive && it.profile == owner }

    fun reassign(tasks: List<TaskItem>, from: String, to: String?): List<TaskItem> =
        tasks.map { if (it.profile == from) it.copy(profile = to) else it }

    /**
     * The [pending] tasks that still fit on a day already holding [day], at
     * most [cap] open per profile. What doesn't fit stays on its old day.
     */
    fun fitting(pending: List<TaskItem>, day: List<TaskItem>, cap: Int): List<TaskItem> {
        val used = day.filter { it.isActive }.groupingBy { it.profile }.eachCount().toMutableMap()
        return pending.filter { task ->
            val count = used[task.profile] ?: 0
            if (count >= cap) false else {
                used[task.profile] = count + 1
                true
            }
        }
    }
}
