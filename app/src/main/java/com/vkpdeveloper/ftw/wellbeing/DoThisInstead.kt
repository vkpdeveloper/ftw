package com.vkpdeveloper.ftw.wellbeing

import android.content.Context
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.tasks.TasksRepository

/** One thing to do instead of the paused app: a line and the app that does it, if one fits. */
data class Instead(val line: String, val appPackage: String?, val appLabel: String?, val isTask: Boolean)

/**
 * Picks the one suggestion for the paused page, in code: a habit still due
 * today first (it has a deadline of today), then the first open task. When
 * an app's name is in the words ("Read on Kindle"), that app is the action.
 */
object DoThisInstead {
    data class App(val pkg: String, val label: String)

    fun pick(habitsLeft: List<String>, openTasks: List<String>, apps: List<App>): Instead? {
        val habit = habitsLeft.firstOrNull()
        val words = habit ?: openTasks.firstOrNull() ?: return null
        val line = if (habit != null) "You have \"$habit\" left today." else "Still open: \"$words\""
        val app = appIn(words, apps)
        return Instead(line, app?.pkg, app?.label, isTask = habit == null)
    }

    /** The longest app name that appears as whole words in [text], so "Google Docs" beats "Docs". */
    fun appIn(text: String, apps: List<App>): App? {
        val lower = " ${text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ")} "
        return apps
            .filter { it.label.length >= 3 }
            .filter { " ${it.label.lowercase()} " in lower }
            .maxByOrNull { it.label.length }
    }

    suspend fun load(context: Context): Instead? {
        val launcher = context.getSystemService(android.content.pm.LauncherApps::class.java)
        val apps = runCatching {
            launcher.getActivityList(null, android.os.Process.myUserHandle())
                .map { App(it.applicationInfo.packageName, it.label.toString()) }
                .filter { it.pkg != context.packageName }
        }.getOrDefault(emptyList())
        val habits = runCatching { HabitsRepository(context).snapshotForHome() }.getOrDefault(emptyList())
            .filter { it.display.canTapToday && !it.display.isDoneToday }
            .map { it.definition.name }
        val tasks = runCatching { TasksRepository(context).todayTasks() }.getOrDefault(emptyList())
            .filter { it.isActive && !it.done }
            .sortedBy { it.order }
            .map { it.text }
        val paused = PausedAppsStore(context)
        val usable = apps.filter { paused.isAllowed(it.pkg) && !DeepModeManager.blocksFromLauncher(context, it.pkg) }
        return pick(habits, tasks, usable)
    }
}
