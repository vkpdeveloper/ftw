package com.vkpdeveloper.ftw.tasks

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.storage.FtwRoot

/**
 * Mirrors the per-day files under `filesDir/tasks` into `<root>/tasks` so the user owns a
 * plain, greppable copy of every day's list — same file-as-truth shape the
 * money log and habits use.
 *
 * The app-internal copy stays canonical; this worker is a one-way export, so a
 * missing or unwritable root simply means no mirror.
 */
class TasksSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val tasksDir = FtwRoot.subDirectory(applicationContext, TasksStore.DIR_NAME)
                ?: return Result.retry()

            for (date in TasksStore.dates(applicationContext).take(MAX_MIRRORED_DAYS)) {
                val local = TasksStore.file(applicationContext, date)
                if (!local.exists()) continue
                val name = "$date.json"
                val target = tasksDir.findFile(name)?.takeIf { it.isFile }
                    ?: FtwRoot.createFile(tasksDir, "application/json", name)
                    ?: continue
                applicationContext.contentResolver.openOutputStream(target.uri, "wt")?.use {
                    it.write(local.readBytes())
                }
            }
            Result.success()
        } catch (t: Throwable) {
            t.printStackTrace()
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "tasks-sync"

        /** Bounded so a long-lived install doesn't rewrite years of files. */
        private const val MAX_MIRRORED_DAYS = 60
    }
}
