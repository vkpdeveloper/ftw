package com.vkpdeveloper.ftw.tasks

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.documentfile.provider.DocumentFile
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
 *
 * Only days whose local file changed since it was last mirrored are written.
 * The folder is listed once per run; a day missing from it is written again.
 */
class TasksSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val tasksDir = FtwRoot.subDirectory(applicationContext, TasksStore.DIR_NAME)
                ?: return Result.retry()

            val mirrored = applicationContext.getSharedPreferences(MIRROR_STATE, Context.MODE_PRIVATE)
            val existing = list(tasksDir)
            val written = mutableMapOf<String, String>()
            for (date in TasksStore.dates(applicationContext).take(MAX_MIRRORED_DAYS)) {
                val local = TasksStore.file(applicationContext, date)
                if (!local.exists()) continue
                val name = "$date.json"
                val stamp = "${local.lastModified()}:${local.length()}"
                val known = existing[name]
                if (known != null && mirrored.getString(date, null) == stamp) continue
                val target = known
                    ?: FtwRoot.createFile(applicationContext, tasksDir, "application/json", name)?.uri
                    ?: continue
                applicationContext.contentResolver.openOutputStream(target, "wt")?.use {
                    it.write(local.readBytes())
                }
                written[date] = stamp
            }
            if (written.isNotEmpty()) mirrored.edit { written.forEach { (date, stamp) -> putString(date, stamp) } }
            Result.success()
        } catch (t: Throwable) {
            t.printStackTrace()
            Result.retry()
        }
    }

    /** File name → uri of everything in [dir], in one query for a picked folder. */
    private fun list(dir: DocumentFile): Map<String, Uri> {
        val uri = dir.uri
        if (uri.scheme == "file") {
            return dir.listFiles().filter { it.isFile }.mapNotNull { file -> file.name?.let { it to file.uri } }.toMap()
        }
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = HashMap<String, Uri>()
        applicationContext.contentResolver.query(children, columns, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                if (rows.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val name = rows.getString(1) ?: continue
                out[name] = DocumentsContract.buildDocumentUriUsingTree(uri, rows.getString(0))
            }
        }
        return out
    }

    companion object {
        const val WORK_NAME = "tasks-sync"

        /** Bounded so a long-lived install doesn't rewrite years of files. */
        private const val MAX_MIRRORED_DAYS = 60

        /** Date → local file's "modified:length" when it was last mirrored. */
        private const val MIRROR_STATE = "tasks_mirror"
    }
}
