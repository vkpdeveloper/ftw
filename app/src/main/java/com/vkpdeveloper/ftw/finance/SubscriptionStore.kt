package com.vkpdeveloper.ftw.finance

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.config.BudgetStore
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Subscription(
    val id: Long,
    val name: String,
    val amount: Double,
    val debitDay: Int,
    val deleted: Boolean = false,
    val debits: List<DebitEntry> = emptyList(),
)

data class DebitEntry(
    val date: String,
    val amount: Double,
)

object SubscriptionStore {

    private const val FINANCE_DIR = "finance"
    private const val FILE_NAME = "subscriptions.json"
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    fun read(context: Context): List<Subscription> {
        val text = readFile(context) ?: return emptyList()
        return parseSubscriptions(text)
    }

    fun write(context: Context, subs: List<Subscription>) {
        val arr = JSONArray()
        subs.forEach { sub ->
            arr.put(JSONObject().apply {
                put("id", sub.id)
                put("name", sub.name)
                put("amount", sub.amount)
                put("debitDay", sub.debitDay)
                put("deleted", sub.deleted)
                put("debits", JSONArray().apply {
                    sub.debits.forEach { d ->
                        put(JSONObject().put("date", d.date).put("amount", d.amount))
                    }
                })
            })
        }
        writeFile(context, arr.toString(2))
        syncBudget(context)
    }

    fun addSubscription(context: Context, name: String, amount: Double, debitDay: Int) {
        val subs = read(context).toMutableList()
        val existing = subs.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (existing >= 0) {
            subs[existing] = subs[existing].copy(deleted = false, amount = amount, debitDay = debitDay)
        } else {
            subs.add(Subscription(System.currentTimeMillis(), name, amount, debitDay))
        }
        write(context, subs)
    }

    fun deleteSubscription(context: Context, id: Long) {
        val subs = read(context).toMutableList()
        val idx = subs.indexOfFirst { it.id == id }
        if (idx >= 0) subs[idx] = subs[idx].copy(deleted = true)
        write(context, subs)
    }

    fun recordDebit(context: Context, id: Long) {
        val subs = read(context).toMutableList()
        val idx = subs.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val sub = subs[idx]
            val entry = DebitEntry(date = dateFormat.format(Date()), amount = sub.amount)
            subs[idx] = sub.copy(debits = sub.debits + entry)
        }
        write(context, subs)
    }

    private fun parseSubscriptions(json: String): List<Subscription> = runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            val debitsArr = obj.optJSONArray("debits") ?: JSONArray()
            Subscription(
                id = obj.optLong("id"),
                name = obj.optString("name", ""),
                amount = obj.optDouble("amount", 0.0),
                debitDay = obj.optInt("debitDay", 1),
                deleted = obj.optBoolean("deleted", false),
                debits = (0 until debitsArr.length()).map { j ->
                    val d = debitsArr.get(j)
                    if (d is JSONObject) {
                        DebitEntry(d.optString("date", ""), d.optDouble("amount", 0.0))
                    } else {
                        DebitEntry(d.toString(), 0.0)
                    }
                },
            )
        }
    }.getOrDefault(emptyList())

    private fun readFile(context: Context): String? {
        val financeDir = financeDir(context) ?: return null
        val file = financeDir.findFile(FILE_NAME) ?: return null
        return runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
    }

    private fun writeFile(context: Context, content: String) {
        val financeDir = financeDir(context) ?: return
        val existing = financeDir.findFile(FILE_NAME)
        val target = existing ?: financeDir.createFile("application/json", FILE_NAME) ?: return
        context.contentResolver.openOutputStream(target.uri, "wt")?.use {
            it.write(content.toByteArray())
        }
    }

    private fun financeDir(context: Context): DocumentFile? {
        val prefs = Prefs(context)
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return null
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return null
        if (!root.canWrite()) return null
        val existing = root.findFile(FINANCE_DIR)
        if (existing != null && existing.isDirectory) return existing
        return root.createDirectory(FINANCE_DIR)
    }

    private fun syncBudget(context: Context) {
        CoroutineScope(Dispatchers.IO).launch { runCatching { BudgetStore.snapshotNow(context) } }
    }
}
