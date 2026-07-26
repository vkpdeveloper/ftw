package com.vkpdeveloper.ftw.tasks

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.data.Prefs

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
            val prefs = Prefs(applicationContext)
            val rootUriRaw = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                ?: return Result.success()
            val root = DocumentFile.fromTreeUri(applicationContext, Uri.parse(rootUriRaw))
                ?: return Result.success()
            if (!root.canWrite()) return Result.success()

            val tasksDir = root.findFile(TasksStore.DIR_NAME)?.takeIf { it.isDirectory }
                ?: root.createDirectory(TasksStore.DIR_NAME)
                ?: return Result.retry()

            for (date in TasksStore.dates(applicationContext).take(MAX_MIRRORED_DAYS)) {
                val local = TasksStore.file(applicationContext, date)
                if (!local.exists()) continue
                val name = "$date.json"
                val target = tasksDir.findFile(name)?.takeIf { it.isFile }
                    ?: tasksDir.createFile("application/json", name)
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
