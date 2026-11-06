package com.vkpdeveloper.ftw.finance.insights

import android.Manifest
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.data.BudgetData
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.homeline.HomeLineItem
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.homeline.HomeLineTap
import com.vkpdeveloper.ftw.homeline.KindSource
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTarget
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane
import com.vkpdeveloper.ftw.ui.compose.screens.settings.formatAmount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Reads the phone's money data for the rules in MoneyRules. All local. */
object MoneyInsights {
    private const val DAY = 24 * 60 * 60_000L
    private val EXCLUDED = setOf("investment", "savings", "self")

    private fun iso() = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    suspend fun debits(context: Context, from: Long, to: Long): List<Debit> = withContext(Dispatchers.IO) {
        val dao = SpentsDatabase.getInstance(context).spentsDao()
        dao.monthlyTransactions(iso().format(Date(from)), iso().format(Date(to)))
            .filter { it.type.equals("debit", ignoreCase = true) && it.category.lowercase(Locale.ROOT) !in EXCLUDED }
            .map { Debit(it.merchant, it.category.ifBlank { "Other" }, it.amount, it.smsReceivedAt) }
    }

    /** The plan's money to spend this month, as the Finance page counts it. */
    fun spendable(context: Context): Double {
        val prefs = Prefs(context)
        val fixed = BudgetData.totalFixedPayments(BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson))
        val subs = SubscriptionStore.read(context).filter { !it.deleted }.sumOf { it.amount }
        return prefs.budgetIncome - prefs.budgetInvestment - prefs.budgetRent - fixed - subs
    }

    suspend fun monthPace(context: Context, now: Long = System.currentTimeMillis()): MonthPace? {
        val spendable = spendable(context)
        if (spendable <= 0.0) return null
        val prefs = Prefs(context)
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val monthStart = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        val fixed = BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson)
        val subs = SubscriptionStore.read(context).filter { !it.deleted }
        val labels = fixed.map { it.label } + subs.map { it.name }
        val amounts = fixed.map { it.amount } + subs.map { it.amount } + prefs.budgetRent
        val variable = debits(context, monthStart, now)
            .filterNot { MonthPaceRule.isFixed(it, labels, amounts) }
            .sumOf { it.amount }
        return MonthPaceRule.pace(variable, spendable, c.get(Calendar.DAY_OF_MONTH), c.getActualMaximum(Calendar.DAY_OF_MONTH))
    }

    fun paceLine(pace: MonthPace): String =
        "At this pace, ${formatAmount(pace.projected)} this month, ${formatAmount(pace.over)} over plan."

    suspend fun unusualSpend(context: Context, now: Long = System.currentTimeMillis()): SpendOutlier? {
        val weekStart = SpentsCalendar.weekStartOf(now)
        val start = iso().parse(weekStart)?.time ?: return null
        val all = debits(context, start - 8 * 7 * DAY, now)
        fun byCategory(list: List<Debit>) = list.groupBy { it.category }.mapValues { (_, d) -> d.sumOf { it.amount } }
        val thisWeek = byCategory(all.filter { it.at >= start })
        val past = (1..8).map { back ->
            val from = start - back * 7 * DAY
            byCategory(all.filter { it.at >= from && it.at < from + 7 * DAY })
        }
        return UnusualSpend.find(thisWeek, past)
    }

    suspend fun foundSubscriptions(context: Context, now: Long = System.currentTimeMillis()): List<FoundSubscription> {
        val tracked = SubscriptionStore.read(context).filter { !it.deleted }.map { it.name }
        val dismissed = Prefs(context).lifeConfig.notSubscriptions
        return SubscriptionFinder.find(debits(context, now - 130 * DAY, now), tracked, dismissed, now)
    }

    /** Days since [packageName] was last open, null when unknown (no usage access or not installed). */
    fun daysSinceOpened(context: Context, packageName: String, now: Long = System.currentTimeMillis()): Int? {
        val installed = runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess
        if (!installed) return null
        val usage = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val stats = runCatching { usage.queryAndAggregateUsageStats(now - 90 * DAY, now) }.getOrNull() ?: return null
        if (stats.isEmpty()) return null
        val last = stats[packageName]?.lastTimeUsed?.takeIf { it > 0 } ?: return 90
        return ((now - last) / DAY).toInt()
    }

    /** Bills from SMS (needs SMS access, already given for spend tracking) and tracked subscriptions. */
    suspend fun billsDue(context: Context, now: Long = System.currentTimeMillis(), withinDays: Int = 7): List<Bill> = withContext(Dispatchers.IO) {
        val sms = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
            runCatching { recentSms(context, now - 45 * DAY) }.getOrDefault(emptyList())
        } else emptyList()
        val fromSms = BillSms.open(sms, now)
        val fromSubs = SubscriptionStore.read(context).filter { !it.deleted }.map { sub ->
            val due = nextDebit(sub.debitDay, now)
            Bill("sub:${sub.id}:${BillSms.dayKey(due)}", sub.name, sub.amount, due, fromSubscription = true)
        }
        val until = BillSms.startOfDay(now) + (withinDays + 1) * DAY
        (fromSms + fromSubs).filter { it.dueAt < until }.sortedBy { it.dueAt }
    }

    fun billLine(bill: Bill, now: Long): String {
        val amount = bill.amount?.let { " ${formatAmount(it)}" }.orEmpty()
        val verb = if (bill.fromSubscription) "renews" else "due"
        return "${bill.name}$amount $verb ${BillSms.dueLabel(bill.dueAt, now)}"
    }

    private fun recentSms(context: Context, since: Long): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        context.contentResolver.query(
            Uri.parse("content://sms/inbox"),
            arrayOf("body", "date"),
            "date > ?",
            arrayOf(since.toString()),
            "date DESC LIMIT 500",
        )?.use { cursor ->
            while (cursor.moveToNext()) out += cursor.getString(0).orEmpty() to cursor.getLong(1)
        }
        return out
    }

    private fun nextDebit(debitDay: Int, now: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = BillSms.startOfDay(now) }
        val today = c.get(Calendar.DAY_OF_MONTH)
        if (debitDay < today) c.add(Calendar.MONTH, 1)
        c.set(Calendar.DAY_OF_MONTH, debitDay.coerceAtMost(c.getActualMaximum(Calendar.DAY_OF_MONTH)))
        return c.timeInMillis
    }
}

/** N48: from 3 days before a bill is due; tap opens Finance. */
object BillsLine : KindSource {
    override val kind = HomeLineKind.BILL
    private const val DAY = 24 * 60 * 60_000L

    override suspend fun items(context: Context, now: Long): List<HomeLineItem> =
        MoneyInsights.billsDue(context, now, withinDays = 3).map { bill ->
            HomeLineItem(
                id = bill.id,
                kind = kind,
                text = MoneyInsights.billLine(bill, now),
                // Sooner is more pressing.
                priority = 60 - ((bill.dueAt - now) / DAY).toInt().coerceIn(0, 3) * 5,
                expiresAt = BillSms.startOfDay(bill.dueAt) + DAY,
                tap = HomeLineTap.Open(HomeTarget.Settings(if (bill.fromSubscription) SettingsPane.SUBSCRIPTIONS else SettingsPane.FINANCE)),
            )
        }
}

/** N82: once a day at most, only for a real outlier; tap opens Spending. */
object SpendLine : KindSource {
    override val kind = HomeLineKind.SPEND
    private const val DAY = 24 * 60 * 60_000L

    override suspend fun items(context: Context, now: Long): List<HomeLineItem> {
        val outlier = MoneyInsights.unusualSpend(context, now) ?: return emptyList()
        return listOf(
            HomeLineItem(
                id = "spend:${outlier.category.lowercase(Locale.ROOT)}:${BillSms.dayKey(now)}",
                kind = kind,
                text = "${outlier.category} is ${formatAmount(outlier.thisWeek)} this week, about ${UnusualSpend.timesLabel(outlier.times)} usual",
                priority = 40,
                expiresAt = BillSms.startOfDay(now) + DAY,
                tap = HomeLineTap.Open(HomeTarget.Settings(SettingsPane.SPENDING)),
            ),
        )
    }
}
