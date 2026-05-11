package com.vkpdeveloper.ftw.finance

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MoneyLogRepository(private val context: Context) {
    private val prefs = Prefs(context)
    private val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
    private val isoDateTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    fun addPending(transaction: PendingMoneyTransaction) {
        val pending = pendingTransactions().toMutableList()
        if (pending.none { it.smsHash == transaction.smsHash }) {
            pending.add(transaction)
            savePending(pending)
        }
    }

    fun firstPending(): PendingMoneyTransaction? = pendingTransactions().firstOrNull()

    fun ensureFinanceDirectory(rootUri: Uri): Result<Unit> = runCatching {
        financeDirectory(rootUri)
    }

    fun finalizePending(
        pending: PendingMoneyTransaction,
        amount: Double,
        category: String,
        accountId: String,
        remark: String,
    ): Result<Unit> = runCatching {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: error("Select a money log folder in Settings first")
        val financeDir = financeDirectory(Uri.parse(rootUri))

        val week = weekRange(pending.smsReceivedAt)
        val fileName = "${week.first}_${week.second}.json"
        val file = financeDir.findFile(fileName) ?: financeDir.createFile("application/json", fileName)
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
                .put("source", "sms")
        )

        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(json.toString(2).toByteArray())
        } ?: error("Could not write $fileName")

        savePending(pendingTransactions().filter { it.id != pending.id })
    }

    private fun financeDirectory(rootUri: Uri): DocumentFile {
        val root = DocumentFile.fromTreeUri(context, rootUri)
            ?: error("Could not open selected money log folder")
        if (!root.canWrite()) {
            error("Selected folder is not writable")
        }
        val existing = root.findFile("finance")
        if (existing != null) {
            if (!existing.isDirectory) {
                error("Selected folder already has a non-folder item named finance")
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
}
