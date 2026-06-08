package com.vkpdeveloper.ftw.finance

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.spents.AccountSum
import com.vkpdeveloper.ftw.finance.spents.CategoryAccountSum
import com.vkpdeveloper.ftw.finance.spents.CategorySum
import com.vkpdeveloper.ftw.finance.spents.MerchantSum
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsRepository
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MonthlySpendReportGenerator(private val context: Context) {
    private val prefs = Prefs(context)
    private val db = SpentsDatabase.getInstance(context)
    private val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
    private val monthTitle = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).apply {
        timeZone = TimeZone.getDefault()
    }

    suspend fun generatePreviousMonth(now: Long = System.currentTimeMillis()): ReportResult? {
        val month = previousMonth(now)
        return generate(month)
    }

    suspend fun generateIfDue(now: Long = System.currentTimeMillis()): ReportResult? {
        val today = Calendar.getInstance().apply { timeInMillis = now }
        if (today.get(Calendar.DAY_OF_MONTH) != 1) return null
        val month = previousMonth(now)
        if (prefs.lastMonthlySpendReportMonth == month.id) return null
        return generate(month)?.also {
            prefs.lastMonthlySpendReportMonth = month.id
        }
    }

    suspend fun generate(month: ReportMonth): ReportResult? {
        SpentsRepository(context).syncAll()

        val dao = db.spentsDao()
        val allRows = dao.monthlyTransactions(month.startDay, month.endDay)

        val spendRows = allRows.filter { it.isDebit() && !it.category.isExcludedFromSpend() }
        val investmentRows = allRows.filter { it.isDebit() && it.category.equals("investment", ignoreCase = true) }
        val savingsRows = allRows.filter { it.isDebit() && it.category.equals("savings", ignoreCase = true) }
        val selfRows = allRows.filter { it.isDebit() && it.category.equals("self", ignoreCase = true) }
        val creditRows = allRows.filter { it.type.equals("credit", ignoreCase = true) }

        val categorySums = dao.monthlySpendByCategory(month.startDay, month.endDay)
        val merchantSums = dao.monthlySpendByMerchant(month.startDay, month.endDay)
        val accountSums = dao.monthlySpendByAccount(month.startDay, month.endDay)
        val categoryAccountSums = dao.monthlySpendByCategoryAndAccount(month.startDay, month.endDay)

        val markdown = buildMarkdown(
            month = month,
            spendTotal = spendRows.sumOf { it.amount },
            investmentTotal = investmentRows.sumOf { it.amount },
            savingsTotal = savingsRows.sumOf { it.amount },
            selfTotal = selfRows.sumOf { it.amount },
            creditTotal = creditRows.sumOf { it.amount },
            transactionCount = spendRows.size,
            categorySums = categorySums,
            merchantSums = merchantSums,
            accountSums = accountSums,
            categoryAccountSums = categoryAccountSums,
        )
        val file = writeReport(month, markdown) ?: return null
        return ReportResult(month = month, uri = file.uri, fileName = file.name ?: reportFileName(month))
    }

    private fun buildMarkdown(
        month: ReportMonth,
        spendTotal: Double,
        investmentTotal: Double,
        savingsTotal: Double,
        selfTotal: Double,
        creditTotal: Double,
        transactionCount: Int,
        categorySums: List<CategorySum>,
        merchantSums: List<MerchantSum>,
        accountSums: List<AccountSum>,
        categoryAccountSums: List<CategoryAccountSum>,
    ): String {
        val topCategory = categorySums.firstOrNull()
        val topMerchant = merchantSums.firstOrNull()
        val topAccount = accountSums.firstOrNull()
        return buildString {
            appendLine("# ${month.title} Spend Report")
            appendLine()
            appendLine("Period: ${month.startDay} to ${month.endDay}")
            appendLine("Generated: ${isoDate.format(Date())}")
            appendLine()
            appendLine("## Summary")
            appendLine()
            appendLine("- Counted spend: ${money(spendTotal)} across $transactionCount debit transactions.")
            appendLine("- Investments: ${money(investmentTotal)}. This is tracked separately and not counted in spend.")
            appendLine("- Savings: ${money(savingsTotal)}. This is tracked separately and not counted in spend.")
            appendLine("- Self: ${money(selfTotal)}. This is tracked separately and not counted in spend.")
            appendLine("- Credits detected: ${money(creditTotal)}.")
            appendLine("- Top category: ${topCategory?.category?.cleanLabel() ?: "None"} (${money(topCategory?.total ?: 0.0)}).")
            appendLine("- Top merchant: ${topMerchant?.merchant?.cleanLabel() ?: "None"} (${money(topMerchant?.total ?: 0.0)}).")
            appendLine("- Top account: ${topAccount?.accountLabel() ?: "None"} (${money(topAccount?.total ?: 0.0)}).")
            appendLine()
            appendLine("## Totals")
            appendLine()
            appendTable(
                headers = listOf("Bucket", "Amount", "Counted in spend"),
                rows = listOf(
                    listOf("Spend", money(spendTotal), "Yes"),
                    listOf("Investments", money(investmentTotal), "No"),
                    listOf("Savings", money(savingsTotal), "No"),
                    listOf("Self", money(selfTotal), "No"),
                    listOf("Credits", money(creditTotal), "No"),
                )
            )
            appendLine()
            appendLine("## Spend By Category")
            appendLine()
            appendTable(
                headers = listOf("Category", "Amount", "Share"),
                rows = categorySums.map {
                    listOf(it.category.cleanLabel(), money(it.total), percent(it.total, spendTotal))
                }
            )
            appendLine()
            appendLine("## Spend By Merchant")
            appendLine()
            appendTable(
                headers = listOf("Merchant", "Amount", "Share"),
                rows = merchantSums.map {
                    listOf(it.merchant.cleanLabel(), money(it.total), percent(it.total, spendTotal))
                }
            )
            appendLine()
            appendLine("## Spend By Bank Account")
            appendLine()
            appendTable(
                headers = listOf("Account", "Amount", "Share"),
                rows = accountSums.map {
                    listOf(it.accountLabel(), money(it.total), percent(it.total, spendTotal))
                }
            )
            appendLine()
            appendLine("## Category By Bank Account")
            appendLine()
            appendTable(
                headers = listOf("Category", "Account", "Amount", "Share"),
                rows = categoryAccountSums.map {
                    listOf(it.category.cleanLabel(), it.accountLabel(), money(it.total), percent(it.total, spendTotal))
                }
            )
            appendLine()
        }
    }

    private fun StringBuilder.appendTable(headers: List<String>, rows: List<List<String>>) {
        appendLine(headers.joinToString(prefix = "| ", separator = " | ", postfix = " |") { it.escapeCell() })
        appendLine(headers.joinToString(prefix = "| ", separator = " | ", postfix = " |") { "---" })
        if (rows.isEmpty()) {
            appendLine(headers.indices.joinToString(prefix = "| ", separator = " | ", postfix = " |") { if (it == 0) "None" else "-" })
            return
        }
        rows.forEach { row ->
            appendLine(row.joinToString(prefix = "| ", separator = " | ", postfix = " |") { it.escapeCell() })
        }
    }

    private fun writeReport(month: ReportMonth, markdown: String): DocumentFile? {
        val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: return null
        val root = DocumentFile.fromTreeUri(context, Uri.parse(rootUri)) ?: return null
        if (!root.canWrite()) return null
        val financeDir = root.findFile("finance")?.takeIf { it.isDirectory }
            ?: root.createDirectory("finance")
            ?: return null
        val reportsDir = financeDir.findFile("reports")?.takeIf { it.isDirectory }
            ?: financeDir.createDirectory("reports")
            ?: return null
        val fileName = reportFileName(month)
        val existing = reportsDir.findFile(fileName)
        if (existing != null && !existing.isFile) return null
        val file = existing ?: reportsDir.createFile("text/markdown", fileName) ?: return null
        context.contentResolver.openOutputStream(file.uri, "wt")?.use {
            it.write(markdown.toByteArray())
        } ?: return null
        return file
    }

    private fun previousMonth(now: Long): ReportMonth {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, -1)
        }
        val start = calendar.clone() as Calendar
        val end = (calendar.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
        }
        val id = SimpleDateFormat("yyyy-MM", Locale.US).format(start.time)
        val idName = SimpleDateFormat("MMMM-yyyy", Locale.US).format(start.time).lowercase(Locale.US)
        return ReportMonth(
            id = id,
            idName = idName,
            title = monthTitle.format(start.time),
            startDay = isoDate.format(start.time),
            endDay = isoDate.format(end.time),
        )
    }

    private fun reportFileName(month: ReportMonth): String = "${month.idName}.md"

    private fun money(amount: Double): String =
        NumberFormat.getCurrencyInstance(Locale("en", "IN")).format(amount)

    private fun percent(value: Double, total: Double): String {
        if (total <= 0.0) return "0%"
        return String.format(Locale.US, "%.1f%%", (value / total) * 100.0)
    }

    private fun String.cleanLabel(): String = trim().ifBlank { "Uncategorized" }

    private fun String.isExcludedFromSpend(): Boolean =
        equals("investment", ignoreCase = true) ||
            equals("savings", ignoreCase = true) ||
            equals("self", ignoreCase = true)

    private fun com.vkpdeveloper.ftw.finance.spents.SpentTransactionEntity.isDebit(): Boolean =
        type.equals("debit", ignoreCase = true)

    private fun String.escapeCell(): String = replace("|", "\\|").replace("\n", " ").trim()

    private fun AccountSum.accountLabel(): String =
        accountLabel(bankName, accountId, accountLast4)

    private fun CategoryAccountSum.accountLabel(): String =
        accountLabel(bankName, accountId, accountLast4)

    private fun accountLabel(bankName: String, accountId: String, accountLast4: String): String {
        val bank = bankName.trim().ifBlank { "Unknown bank" }
        val suffix = accountLast4.trim().ifBlank {
            accountId.trim().takeIf { it.isNotBlank() }?.takeLast(4).orEmpty()
        }
        return if (suffix.isBlank()) bank else "$bank ****$suffix"
    }

    data class ReportMonth(
        val id: String,
        val idName: String,
        val title: String,
        val startDay: String,
        val endDay: String,
    )

    data class ReportResult(
        val month: ReportMonth,
        val uri: Uri,
        val fileName: String,
    )
}
