package com.vkpdeveloper.ftw.backup.archive

import android.content.Context
import android.os.Build
import com.vkpdeveloper.ftw.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds a backup archive in `cacheDir`.
 *
 * Two passes: gather every payload in memory (all of it is text and compresses
 * 5-10x, so a typical install is a few hundred KB), hash each one, then stream
 * the zip with `manifest.json` written first so a reader can validate before
 * inflating anything else.
 *
 * The caller owns the returned file and **must delete it** once uploaded.
 */
object BackupArchiver {

    /** What new backups are called. */
    const val NAME_PREFIX = "calmos-backup"

    /** What backups were called before CalmOS; still listed and restored. */
    const val LEGACY_NAME_PREFIX = "ftw-backup"

    val NAME_PREFIXES = listOf(NAME_PREFIX, LEGACY_NAME_PREFIX)

    /** True for an archive this app wrote, under its current or its old name. */
    fun isBackupName(name: String): Boolean =
        name.endsWith(".zip") && NAME_PREFIXES.any { name.startsWith("$it-") }

    data class Result(
        val file: File,
        val manifest: BackupManifest,
        /** SHA-256 over the payloads, excluding the manifest's own timestamp. */
        val contentHash: String,
    )

    suspend fun build(context: Context): Result = withContext(Dispatchers.IO) {
        val payloads = LinkedHashMap<String, ByteArray>()

        // Settings.
        payloads[PrefsCodec.FILE_NAME] = PrefsCodec.export(context).toByteArray(Charsets.UTF_8)

        // Habit check-ins — the one thing that exists nowhere but the local DB.
        val (habitsJson, habitCounts) = HabitsCodec.export(context)
        payloads[HabitsCodec.FILE_NAME] = habitsJson.toByteArray(Charsets.UTF_8)

        // Daily tasks.
        val tasks = TasksCodec.export(context)
        payloads[TasksCodec.FILE_NAME] = tasks.text.toByteArray(Charsets.UTF_8)

        // What search learned from your opens (no typed text).
        payloads[UsageCodec.FILE_NAME] = UsageCodec.export(context).toByteArray(Charsets.UTF_8)

        // Everything under the FTW Root.
        val safEntries = SafTreeCodec.export(context)
        safEntries.forEach { payloads[SafTreeCodec.PREFIX + it.relativePath] = it.bytes }
        val safCounts = SafTreeCodec.counts(safEntries)

        val counts = mapOf(
            "habits" to habitCounts.habits,
            "habitCheckIns" to habitCounts.checkIns,
            "tasks" to tasks.taskCount,
            "taskDays" to tasks.dayCount,
            "transactions" to safCounts.transactions,
            "conversations" to safCounts.conversations,
            "quickLogEntries" to safCounts.quickLogEntries,
            "reports" to safCounts.reports,
            "financeFiles" to safCounts.financeFiles,
            "prefKeys" to PrefsCodec.exportedKeyCount(context),
        )

        val entries = payloads.map { (path, bytes) ->
            BackupManifest.Entry(path = path, size = bytes.size.toLong(), sha256 = sha256(bytes))
        }

        val manifest = BackupManifest(
            version = BackupManifest.CURRENT_VERSION,
            createdAt = System.currentTimeMillis(),
            appVersionCode = BuildConfig.VERSION_CODE,
            appVersionName = BuildConfig.VERSION_NAME,
            applicationId = BuildConfig.APPLICATION_ID,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidSdk = Build.VERSION.SDK_INT,
            encryption = BackupManifest.ENCRYPTION_NONE,
            counts = counts,
            entries = entries,
        )

        // Hash of the payload digests only. createdAt changes every run, so
        // including the manifest would defeat the "nothing changed, skip the
        // upload" check in BackupWorker.
        val contentHash = sha256(
            entries.joinToString("\n") { "${it.path}:${it.sha256}" }.toByteArray(Charsets.UTF_8),
        )

        // Unique per call: a manual "Back up now" can overlap the daily worker,
        // and a shared path would have one run uploading the other's
        // half-written zip.
        val target = File.createTempFile("$NAME_PREFIX-", ".zip", context.cacheDir)

        try {
            ZipOutputStream(target.outputStream().buffered()).use { zip ->
                zip.setLevel(Deflater.BEST_COMPRESSION)
                write(zip, BackupManifest.FILE_NAME, manifest.toJson().toByteArray(Charsets.UTF_8))
                payloads.forEach { (path, bytes) -> write(zip, path, bytes) }
            }
        } catch (error: Throwable) {
            // The caller only learns the path on success, so a half-written zip
            // would otherwise sit in cacheDir with nobody able to clean it up.
            target.delete()
            throw error
        }

        Result(file = target, manifest = manifest, contentHash = contentHash)
    }

    /** `calmos-backup-2026-07-30T10-30-00Z.zip` — sorts chronologically by name. */
    fun fileNameFor(now: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(now))
        return "$NAME_PREFIX-$stamp.zip"
    }

    private fun write(zip: ZipOutputStream, path: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(bytes)
        zip.closeEntry()
    }

    internal fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
