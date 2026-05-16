package com.vkpdeveloper.ftw.finance.spents

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Reconciles weekly canonical JSON files (under `<root>/finance/`) into the
 * Room-backed Spents cache.
 *
 * The JSON files are the source of truth. Room is rebuildable.
 *
 * Per-week change detection uses content SHA-256 against [FileStateEntity].
 * Weeks with files removed from disk are deleted from the cache.
 */
class SpentsRepository(private val context: Context) {

    private val db = SpentsDatabase.getInstance(context)
    private val spentsDao get() = db.spentsDao()
    private val fileStateDao get() = db.fileStateDao()
    private val prefs = Prefs(context)

    private val isoDateTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    /**
     * Reconcile all weekly files. Returns the number of weeks whose rows were
     * rewritten (skipped weeks don't count).
     */
    suspend fun syncAll(): SyncOutcome {
        val financeDir = financeDirectoryOrNull() ?: return SyncOutcome(rebuilt = 0, removed = 0, total = 0)

        val files = financeDir.listFiles()
            .filter { it.isFile && weekRangeFromName(it.name.orEmpty()) != null }
        val onDiskByWeek = files.associateBy { weekRangeFromName(it.name.orEmpty())!!.first }

        var rebuilt = 0
        for ((weekStart, file) in onDiskByWeek) {
            if (syncWeekFile(weekStart, file)) rebuilt++
        }

        // Remove weeks whose files have disappeared from disk.
        val tracked = fileStateDao.all()
        val orphaned = tracked.filter { it.weekStart !in onDiskByWeek }
        for (state in orphaned) {
            spentsDao.deleteWeek(state.weekStart)
            fileStateDao.delete(state.weekStart)
        }
        return SyncOutcome(rebuilt = rebuilt, removed = orphaned.size, total = onDiskByWeek.size)
    }

    /**
     * Reconcile a single week (used right after a transaction is finalized).
     * Returns true if rows for this week were rewritten.
     */
    suspend fun syncWeek(weekStart: String): Boolean {
        val financeDir = financeDirectoryOrNull() ?: return false
        val match = financeDir.listFiles()
            .firstOrNull {
                it.isFile && weekRangeFromName(it.name.orEmpty())?.first == weekStart
            }
        if (match == null) {
            spentsDao.deleteWeek(weekStart)
            fileStateDao.delete(weekStart)
            return true
        }
        return syncWeekFile(weekStart, match)
    }

    /**
     * Wipe Room and reparse everything from disk.
     */
    suspend fun rebuildAll(): SyncOutcome {
        spentsDao.deleteAll()
        fileStateDao.deleteAll()
        return syncAll()
    }

    // ── internals ────────────────────────────────────────────────────────────

    private suspend fun syncWeekFile(weekStart: String, file: DocumentFile): Boolean {
        val bytes = readFileBytes(file.uri) ?: return false
        val length = bytes.size.toLong()
        val lastModified = runCatching { file.lastModified() }.getOrDefault(0L)
        val existing = fileStateDao.get(weekStart)
        if (existing != null &&
            existing.length == length &&
            existing.lastModified == lastModified
        ) {
            // Fast path: very likely unchanged. Hash check anyway only on the
            // periodic sync would be more thorough, but length+mtime equality is
            // sufficient in practice; the manual rebuild button provides an
            // escape hatch.
            return false
        }
        val hash = sha256(bytes)
        if (existing != null && existing.sha256 == hash) {
            // Length/mtime drifted but content is identical — refresh the
            // metadata so we hit the fast path next time.
            fileStateDao.upsert(
                existing.copy(
                    length = length,
                    lastModified = lastModified,
                    syncedAt = System.currentTimeMillis(),
                )
            )
            return false
        }

        val rows = parseWeekRows(weekStart, bytes)
        spentsDao.deleteWeek(weekStart)
        if (rows.isNotEmpty()) spentsDao.upsertAll(rows)

        fileStateDao.upsert(
            FileStateEntity(
                weekStart = weekStart,
                fileName = file.name.orEmpty(),
                length = length,
                lastModified = lastModified,
                sha256 = hash,
                syncedAt = System.currentTimeMillis(),
            )
        )
        return true
    }

    private fun parseWeekRows(weekStart: String, bytes: ByteArray): List<SpentTransactionEntity> {
        val text = String(bytes, Charsets.UTF_8).trim()
        if (text.isEmpty()) return emptyList()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val storedWeekStart = root.optString("weekStart").ifBlank { weekStart }
        val storedWeekEnd = root.optString("weekEnd")
        val days = root.optJSONObject("days") ?: return emptyList()

        val rows = mutableListOf<SpentTransactionEntity>()
        val dayKeys = days.keys()
        while (dayKeys.hasNext()) {
            val day = dayKeys.next()
            val entries = days.optJSONArray(day) ?: continue
            for (i in 0 until entries.length()) {
                val tx = entries.optJSONObject(i) ?: continue
                rows.add(toEntity(storedWeekStart, storedWeekEnd, day, tx))
            }
        }
        return rows
    }

    private fun toEntity(
        weekStart: String,
        weekEnd: String,
        day: String,
        tx: JSONObject,
    ): SpentTransactionEntity {
        val smsReceivedAt = when (val raw = tx.opt("smsReceivedAt")) {
            is Number -> raw.toLong()
            is String -> runCatching { isoDateTime.parse(raw)?.time }.getOrNull() ?: 0L
            else -> 0L
        }
        val transactionHash = tx.optString("transactionHash")
            .ifBlank { tx.optString("smsHash") }
            .ifBlank { tx.optString("id") }
            .ifBlank { "${day}_${tx.optString("merchant")}_${tx.optDouble("amount")}_$smsReceivedAt" }
        return SpentTransactionEntity(
            transactionHash = transactionHash,
            id = tx.optString("id"),
            weekStart = weekStart,
            weekEnd = weekEnd,
            day = day,
            smsReceivedAt = smsReceivedAt,
            amount = tx.optDouble("amount", 0.0),
            detectedAmount = tx.optDouble("detectedAmount", 0.0),
            currency = tx.optString("currency", "INR"),
            type = tx.optString("type", "debit"),
            category = tx.optString("category"),
            merchant = tx.optString("merchant"),
            accountId = tx.optString("accountId"),
            accountLast4 = tx.optString("accountLast4"),
            bankName = tx.optString("bankName"),
            paymentRail = tx.optString("paymentRail"),
            upiMode = tx.optString("upiMode"),
            reference = tx.optString("reference"),
            remark = tx.optString("remark"),
            source = tx.optString("source", "sms"),
            amountConfirmed = tx.optBoolean("amountConfirmed", false),
        )
    }

    private fun financeDirectoryOrNull(): DocumentFile? {
        val rootUriRaw = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return null
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUriRaw)) ?: return null
        if (!root.canRead()) return null
        val finance = root.findFile("finance") ?: return null
        if (!finance.isDirectory) return null
        return finance
    }

    private fun readFileBytes(uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.getOrNull()

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append("%02x".format(b))
        return sb.toString()
    }

    /** "2024-04-01_2024-04-07.json" → ("2024-04-01", "2024-04-07"). */
    private fun weekRangeFromName(name: String): Pair<String, String>? {
        val match = WEEK_FILE_REGEX.matchEntire(name) ?: return null
        return match.groupValues[1] to match.groupValues[2]
    }

    data class SyncOutcome(val rebuilt: Int, val removed: Int, val total: Int)

    companion object {
        private val WEEK_FILE_REGEX =
            Regex("""^(\d{4}-\d{2}-\d{2})_(\d{4}-\d{2}-\d{2})\.json$""")
    }
}
