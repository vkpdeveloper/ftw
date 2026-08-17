package com.vkpdeveloper.ftw.hiddenapps

import android.content.Context
import android.util.Log
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class HiddenAppOpenEntry(
    val openedAt: String,
    val appName: String,
    val packageName: String,
    val activityClassName: String?,
    val user: String,
    val reason: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("openedAt", openedAt)
        .put("appName", appName)
        .put("packageName", packageName)
        .put("user", user)
        .put("reason", reason)
        .apply {
            activityClassName?.let { put("activityClassName", it) }
        }
}

object HiddenAppOpenJournal {
    private const val TAG = "HiddenAppOpenJournal"
    private const val LOGS_DIRECTORY = "logs"
    private const val FILE_NAME = "hidden-app-opens.json"
    private const val SCHEMA_VERSION = 1

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = ReentrantLock()

    fun recordOpened(
        context: Context,
        app: AppModel,
        reason: String,
        now: Long = System.currentTimeMillis(),
    ) {
        val appContext = context.applicationContext
        val entry = HiddenAppOpenEntry(
            openedAt = timestamp(now),
            appName = app.appLabel,
            packageName = app.appPackage,
            activityClassName = app.activityClassName,
            user = app.user.toString(),
            reason = reason,
        )
        scope.launch {
            append(appContext, entry)
                .onFailure { Log.e(TAG, "Could not record hidden app open", it) }
        }
    }

    internal fun append(context: Context, entry: HiddenAppOpenEntry): Result<Unit> = runCatching {
        writeLock.withLock {
            val logsDirectory = FtwRoot.subDirectory(context, LOGS_DIRECTORY)
                ?: error("Could not open FTW logs directory")
            val file = FtwRoot.createFile(logsDirectory, "application/json", FILE_NAME)
                ?: error("Could not create $FILE_NAME")
            val existing = context.contentResolver.openInputStream(file.uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            val document = if (existing.isBlank()) {
                JSONObject()
                    .put("version", SCHEMA_VERSION)
                    .put("opens", JSONArray())
            } else {
                JSONObject(existing).also {
                    require(it.optInt("version", SCHEMA_VERSION) == SCHEMA_VERSION) {
                        "Unsupported hidden app journal version"
                    }
                }
            }
            val entries = document.optJSONArray("opens")
                ?: error("Hidden app journal is missing its opens array")
            entries.put(entry.toJson())

            context.contentResolver.openOutputStream(file.uri, "wt")?.use {
                it.write(document.toString(2).toByteArray(Charsets.UTF_8))
            } ?: error("Could not write $FILE_NAME")
        }
    }

    internal fun timestamp(now: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(now))
}
