package com.vkpdeveloper.ftw.finance

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import com.vkpdeveloper.ftw.storage.FtwRoot
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MoneyLogRepository(private val context: Context) {
    companion object {
        /** Bumped whenever the waiting spends change, so open screens can refresh. */
        val changes = kotlinx.coroutines.flow.MutableStateFlow(0)
    }

    private val prefs = Prefs(context)
    private val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
    private val isoDateTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    fun addPending(transaction: PendingMoneyTransaction) {
        val pending = pendingTransactions().toMutableList()
        val processed = processedTransactionHashes()
        if (
            transaction.transactionHash !in processed &&
            transaction.sourceHash !in processed &&
            pending.none { it.transactionHash == transaction.transactionHash || it.sourceHash == transaction.sourceHash }
        ) {
            pending.add(transaction)
            savePending(pending)
            if (transaction.source != "manual" && transaction.source != "reconciliation") {
                CurrencyController.adoptFromBank(prefs, transaction.currency)
            }
        }
    }

    /** The next spend to pop up. Ones left for later wait in Notifications instead. */
    fun firstPending(): PendingMoneyTransaction? = pendingTransactions().firstOrNull { !it.later }

    /** Every spend not yet saved or discarded, oldest first. */
    fun allPending(): List<PendingMoneyTransaction> = pendingTransactions()

    fun leaveForLater(pending: PendingMoneyTransaction) {
        savePending(pendingTransactions().map { if (it.id == pending.id) it.copy(later = true) else it })
    }

    fun ensureFinanceDirectory(): Result<Unit> = runCatching { financeDirectory() }

    fun finalizePending(
        pending: PendingMoneyTransaction,
        amount: Double,
        category: String,
        accountId: String,
        remark: String,
    ): Result<Unit> = runCatching {
        val financeDir = financeDirectory()

        val week = weekRange(pending.smsReceivedAt)
        val fileName = "${week.first}_${week.second}.json"
        val file = FtwRoot.createFile(context, financeDir, "application/json", fileName)
            ?: error("Could not create $fileName")

        val existingText = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?.takeIf { it.isNotBlank() }
        val json = existingText?.let { JSONObject(it) } ?: JSONObject()
            .put("weekStart", week.first)
            .put("weekEnd", week.second)
            .put("days", JSONObject())

        val days = json.optJSONObject("days") ?: JSONObject().also { json.put("days", it) }
        val dayKey = isoDate.format(Date(pending.smsReceivedAt))
        val entries = days.optJSONArray(dayKey) ?: JSONArray().also { days.put(dayKey, it) }
        entries.put(
            pending.toJson()
                .put("amount", amount)
                .put("category", category)
                .put("accountId", accountId)
                .put("remark", remark)
                .put("amountConfirmed", amount == pending.detectedAmount)
                .put("smsReceivedAt", isoDateTime.format(Date(pending.smsReceivedAt)))
                .put("source", pending.source)
        )

        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(json.toString(2).toByteArray())
        } ?: error("Could not write $fileName")

        addProcessedHashes(pending)
        savePending(pendingTransactions().filter { it.id != pending.id })
        enqueueWeekSync(week.first)
    }

    /**
     * Takes back a save made moments ago: removes its entry from the week file
     * and puts the spend back where it was waiting.
     */
    fun undoFinalize(pending: PendingMoneyTransaction): Result<Unit> = runCatching {
        val week = weekRange(pending.smsReceivedAt)
        val file = FtwRoot.child(context, financeDirectory(), "${week.first}_${week.second}.json")
            ?: error("Could not find the saved spend")
        val json = context.contentResolver.openInputStream(file.uri)
            ?.bufferedReader()
            ?.use { JSONObject(it.readText()) }
            ?: error("Could not read the saved spend")
        val days = json.optJSONObject("days")
        val dayKey = isoDate.format(Date(pending.smsReceivedAt))
        val entries = days?.optJSONArray(dayKey) ?: error("Could not find the saved spend")
        val index = (entries.length() - 1 downTo 0).firstOrNull { entries.getJSONObject(it).optString("id") == pending.id }
            ?: error("Could not find the saved spend")
        entries.remove(index)
        if (entries.length() == 0) days.remove(dayKey)
        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(json.toString(2).toByteArray())
        } ?: error("Could not write ${file.name}")

        val hashes = setOf(pending.transactionHash, pending.sourceHash, pending.smsHash)
        val kept = JSONArray()
        processedTransactionHashes().filter { it !in hashes }.forEach { kept.put(it) }
        prefs.processedMoneyTransactionsJson = kept.toString()
        savePending(listOf(pending) + pendingTransactions().filter { it.id != pending.id })
        enqueueWeekSync(week.first)
    }

    /**
     * Drops a prompt without logging it: a misread SMS or a mistyped quick log.
     * Marked processed so the same message doesn't prompt again.
     */
    fun discardPending(pending: PendingMoneyTransaction) {
        addProcessedHashes(pending)
        savePending(pendingTransactions().filter { it.id != pending.id })
    }

    fun enqueueNightlyReconciliationIfNeeded(now: Long = System.currentTimeMillis()): Boolean {
        val calendar = Calendar.getInstance().apply { timeInMillis = now }
        if (calendar.get(Calendar.HOUR_OF_DAY) < 23) return false
        val today = isoDate.format(Date(now))
        if (prefs.lastMoneyReconciliationDate == today) return false
        val pending = pendingTransactions()
        if (pending.any { it.source == "reconciliation" && isoDate.format(Date(it.smsReceivedAt)) == today }) {
            prefs.lastMoneyReconciliationDate = today
            return false
        }
        addPending(SmsTransactionParser.reconciliation(now))
        prefs.lastMoneyReconciliationDate = today
        return true
    }

    private fun financeDirectory(): DocumentFile {
        val root = FtwRoot.dir(context) ?: error("Could not open the storage folder")
        val existing = FtwRoot.child(context, root, "finance")
        if (existing != null) {
            if (!existing.isDirectory) {
                error("The root already has a non-folder item named finance")
            }
            return existing
        }
        return root.createDirectory("finance")
            ?: error("Could not create finance folder")
    }

    private fun pendingTransactions(): List<PendingMoneyTransaction> {
        val raw = prefs.pendingMoneyTransactionsJson
        if (raw.isBlank()) return emptyList()
        val array = JSONArray(raw)
        return List(array.length()) { PendingMoneyTransaction.fromJson(array.getJSONObject(it)) }
    }

    private fun savePending(transactions: List<PendingMoneyTransaction>) {
        val array = JSONArray()
        transactions.forEach { array.put(it.toJson()) }
        prefs.pendingMoneyTransactionsJson = array.toString()
        changes.value++
    }

    private fun processedTransactionHashes(): Set<String> {
        val raw = prefs.processedMoneyTransactionsJson
        if (raw.isBlank()) return emptySet()
        val array = JSONArray(raw)
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf { value -> value.isNotBlank() } }.toSet()
    }

    private fun addProcessedHashes(transaction: PendingMoneyTransaction) {
        val hashes = processedTransactionHashes().toMutableList()
        listOf(transaction.transactionHash, transaction.sourceHash, transaction.smsHash)
            .filter { it.isNotBlank() && it !in hashes }
            .forEach { hashes.add(it) }
        val trimmed = hashes.takeLast(500)
        val array = JSONArray()
        trimmed.forEach { array.put(it) }
        prefs.processedMoneyTransactionsJson = array.toString()
    }

    private fun weekRange(timestamp: Long): Pair<String, String> {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = timestamp
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        }
        val start = isoDate.format(calendar.time)
        calendar.add(Calendar.DAY_OF_MONTH, 6)
        val end = isoDate.format(calendar.time)
        return start to end
    }

    private fun enqueueWeekSync(weekStart: String) {
        val request = OneTimeWorkRequestBuilder<SpentsSyncWorker>()
            .setInputData(SpentsSyncWorker.weekData(weekStart))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "${Constants.SPENTS_SYNC_ONESHOT_PREFIX}$weekStart",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
