package com.vkpdeveloper.ftw.finance.insights

import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One debit, as the insights read it. */
data class Debit(val merchant: String, val category: String, val amount: Double, val at: Long)

// ── Month pace (N85) ────────────────────────────────────────────────────────

data class MonthPace(val spent: Double, val projected: Double, val spendable: Double) {
    val over: Double get() = projected - spendable
}

/**
 * Where this month's day-to-day spend is heading, in code. Fixed payments
 * (rent, the plan's fixed rows, tracked subscriptions) are left out of the
 * pace, since they land once and would skew the first days.
 */
object MonthPaceRule {
    /** Too early in the month to say anything fair. */
    const val MIN_DAY = 5
    private const val SLACK = 1.1

    fun pace(variableSpent: Double, spendable: Double, dayOfMonth: Int, daysInMonth: Int): MonthPace? {
        if (spendable <= 0.0 || dayOfMonth < MIN_DAY || variableSpent <= 0.0) return null
        val projected = variableSpent / dayOfMonth * daysInMonth
        return MonthPace(variableSpent, projected, spendable).takeIf { projected > spendable * SLACK }
    }

    /** A debit for a fixed amount the plan already counts. */
    fun isFixed(debit: Debit, fixedLabels: List<String>, fixedAmounts: List<Double>): Boolean {
        val merchant = debit.merchant.lowercase(Locale.ROOT)
        if (fixedLabels.any { it.length >= 3 && it.lowercase(Locale.ROOT) in merchant }) return true
        return fixedAmounts.any { it > 0 && abs(it - debit.amount) <= it * 0.01 }
    }
}

// ── Unusual spend (N82) ─────────────────────────────────────────────────────

data class SpendOutlier(val category: String, val thisWeek: Double, val usual: Double) {
    val times: Double get() = thisWeek / usual
}

/** A category well above its usual week: 1.7 times the median of the last 8 weeks and a real amount over. */
object UnusualSpend {
    const val RATIO = 1.7
    const val MIN_EXTRA = 1000.0
    /** Weeks of history needed before anything counts as unusual. */
    const val MIN_WEEKS = 4

    fun find(thisWeek: Map<String, Double>, pastWeeks: List<Map<String, Double>>): SpendOutlier? {
        if (pastWeeks.count { it.isNotEmpty() } < MIN_WEEKS) return null
        return thisWeek.mapNotNull { (category, total) ->
            val usual = median(pastWeeks.map { it[category] ?: 0.0 })
            SpendOutlier(category, total, usual).takeIf {
                usual > 0.0 && total >= usual * RATIO && total - usual >= MIN_EXTRA
            }
        }.maxByOrNull { it.thisWeek - it.usual }
    }

    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** "about 2x", "about 2.5x": rounded to the half. */
    fun timesLabel(times: Double): String {
        val halves = (times * 2).roundToInt() / 2.0
        return if (halves % 1.0 == 0.0) "${halves.toInt()}x" else "${halves}x"
    }
}

// ── Subscription finder (N83) ───────────────────────────────────────────────

data class FoundSubscription(
    val key: String,
    val name: String,
    val amount: Double,
    val lastDebit: Long,
    val packageName: String?,
)

/**
 * Recurring debits in the spend history: the same merchant, a similar amount
 * (within 10%) and 25 to 35 days apart, still charging in the last 40 days.
 */
object SubscriptionFinder {
    private const val DAY = 24 * 60 * 60_000L
    private val GAP = 25 * DAY..35 * DAY
    private const val STALE = 40 * DAY

    /** Merchant words to the app they bill for, so "last opened" can be shown. */
    val KNOWN_APPS = linkedMapOf(
        "netflix" to "com.netflix.mediaclient",
        "hotstar" to "in.startv.hotstar",
        "spotify" to "com.spotify.music",
        "youtube" to "com.google.android.youtube",
        "prime video" to "com.amazon.avod.thirdpartyclient",
        "zee5" to "com.graymatrix.did",
        "sonyliv" to "com.sonyliv",
        "jiocinema" to "com.jio.media.ondemand",
        "audible" to "com.audible.application",
        "kindle" to "com.amazon.kindle",
        "linkedin" to "com.linkedin.android",
        "duolingo" to "com.duolingo",
        "headspace" to "com.getsomeheadspace.android",
        "cult" to "fit.cure.android",
        "swiggy one" to "in.swiggy.android",
        "zomato gold" to "com.application.zomato",
        "chatgpt" to "com.openai.chatgpt",
        "openai" to "com.openai.chatgpt",
        "apple" to "com.apple.android.music",
        "tinder" to "com.tinder",
        "bumble" to "com.bumble.app",
    )

    fun key(merchant: String): String =
        merchant.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z ]+"), " ")
            .replace(Regex("\\b(upi|pvt|ltd|limited|india|technologies|digital|services|payments?|ind|in|com|www)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun find(
        debits: List<Debit>,
        tracked: List<String>,
        dismissed: Collection<String>,
        now: Long,
    ): List<FoundSubscription> {
        val trackedKeys = tracked.map(::key).filter { it.isNotBlank() }
        return debits
            .filter { it.amount > 0 }
            .groupBy { key(it.merchant) }
            .filterKeys { k -> k.length >= 3 && k !in dismissed && trackedKeys.none { it in k || k in it } }
            .mapNotNull { (k, list) ->
                val sorted = list.sortedBy { it.at }
                val runs = sorted.zipWithNext().filter { (a, b) ->
                    (b.at - a.at) in GAP && abs(a.amount - b.amount) <= maxOf(a.amount, b.amount) * 0.1
                }
                val last = sorted.last()
                if (runs.isEmpty() || now - last.at > STALE) return@mapNotNull null
                FoundSubscription(
                    key = k,
                    name = pretty(last.merchant),
                    amount = last.amount,
                    lastDebit = last.at,
                    packageName = KNOWN_APPS.entries.firstOrNull { it.key in k }?.value,
                )
            }
            .sortedByDescending { it.amount }
    }

    fun pretty(merchant: String): String =
        merchant.trim().split(Regex("\\s+")).joinToString(" ") { word ->
            if (word.length <= 3 && word.all { it.isUpperCase() }) word
            else word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
        }

    /** The day of the month the next charge is likely on, for adding it as a tracked subscription. */
    fun debitDay(at: Long): Int = Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.DAY_OF_MONTH)
}

// ── Bills due (N48) ─────────────────────────────────────────────────────────

data class Bill(val id: String, val name: String, val amount: Double?, val dueAt: Long, val fromSubscription: Boolean = false)

/**
 * Bill reminders in SMS: a "due" word, an amount and a due date. Payment
 * confirmations are skipped, and a later "payment received" for the same
 * kind of bill clears it.
 */
object BillSms {
    private val AMOUNT = Regex("(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val DUE = Regex("\\bdue\\b", RegexOption.IGNORE_CASE)
    private val PAID = Regex(
        "\\b(payment (?:of .{0,30})?(?:has been |is )?received|thank you for (?:your |the )?payment|has been paid|successfully paid|paid successfully)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val DATE_NUMERIC = Regex("\\b(\\d{1,2})[-/.](\\d{1,2})[-/.](\\d{2,4})\\b")
    private val DATE_DAY_MONTH = Regex("\\b(\\d{1,2})(?:st|nd|rd|th)?[- ]?(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[-, ]*(\\d{2,4})?\\b", RegexOption.IGNORE_CASE)
    private val DATE_MONTH_DAY = Regex("\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[- ](\\d{1,2})(?:st|nd|rd|th)?(?:,? (\\d{4}))?\\b", RegexOption.IGNORE_CASE)

    private val KINDS = listOf(
        "Card bill" to "credit card|card bill|card statement|card ending",
        "Electricity bill" to "electricity|power bill|bescom|msedcl|tata power",
        "Internet bill" to "broadband|fib(?:er|re)|internet",
        "Phone bill" to "postpaid|mobile bill",
        "EMI" to "emi|loan",
        "Insurance" to "insurance|premium",
        "Gas bill" to "gas",
        "Water bill" to "water",
        "Rent" to "rent",
    ).map { (name, words) -> name to Regex("\\b(?:$words)\\b", RegexOption.IGNORE_CASE) }

    fun kind(body: String): String = KINDS.firstOrNull { it.second.containsMatchIn(body) }?.first ?: "Bill"

    fun isPayment(body: String): Boolean = PAID.containsMatchIn(body)

    fun parse(body: String, receivedAt: Long): Bill? {
        if (!DUE.containsMatchIn(body) || isPayment(body)) return null
        val afterDue = body.substring(DUE.find(body)!!.range.first)
        val dueAt = date(afterDue, receivedAt) ?: date(body, receivedAt) ?: return null
        // A due date long past the message, or far ahead, is some other date.
        if (dueAt < startOfDay(receivedAt) || dueAt - receivedAt > 60L * 24 * 60 * 60_000) return null
        val amount = AMOUNT.findAll(body)
            .mapNotNull { it.groupValues[1].replace(",", "").toDoubleOrNull() }
            .firstOrNull { it > 0 }
        val name = kind(body)
        return Bill(id = "bill:${name.lowercase(Locale.ROOT)}:${dayKey(dueAt)}", name = name, amount = amount, dueAt = dueAt)
    }

    /** Bills from messages, newest wins per kind, minus ones a later payment message cleared. */
    fun open(messages: List<Pair<String, Long>>, now: Long): List<Bill> {
        val sorted = messages.sortedBy { it.second }
        val bills = linkedMapOf<String, Bill>()
        sorted.forEach { (body, at) ->
            val bill = parse(body, at)
            when {
                bill != null -> bills[bill.name] = bill
                isPayment(body) -> bills.remove(kind(body))
            }
        }
        return bills.values.filter { it.dueAt >= startOfDay(now) }.sortedBy { it.dueAt }
    }

    private fun date(text: String, receivedAt: Long): Long? {
        val now = Calendar.getInstance().apply { timeInMillis = receivedAt }
        DATE_NUMERIC.find(text)?.let { m ->
            val (d, mo, y) = m.destructured
            return at(year(y, now), mo.toInt() - 1, d.toInt())
        }
        DATE_DAY_MONTH.find(text)?.let { m ->
            val month = MONTHS.indexOf(m.groupValues[2].lowercase(Locale.ROOT).take(3))
            return guessYear(m.groupValues[3], month, m.groupValues[1].toInt(), now)
        }
        DATE_MONTH_DAY.find(text)?.let { m ->
            val month = MONTHS.indexOf(m.groupValues[1].lowercase(Locale.ROOT).take(3))
            return guessYear(m.groupValues[3], month, m.groupValues[2].toInt(), now)
        }
        return null
    }

    private fun guessYear(year: String, month: Int, day: Int, now: Calendar): Long? {
        if (year.isNotBlank()) return at(year(year, now), month, day)
        val thisYear = at(now.get(Calendar.YEAR), month, day) ?: return null
        // "due 3 Jan" read in December is next year.
        return if (thisYear < now.timeInMillis - 30L * 24 * 60 * 60_000) at(now.get(Calendar.YEAR) + 1, month, day) else thisYear
    }

    private fun year(text: String, now: Calendar): Int = when {
        text.length == 2 -> 2000 + text.toInt()
        text.length == 4 -> text.toInt()
        else -> now.get(Calendar.YEAR)
    }

    private fun at(year: Int, month: Int, day: Int): Long? {
        if (month !in 0..11 || day !in 1..31) return null
        val c = Calendar.getInstance().apply {
            clear()
            set(year, month, 1)
        }
        if (day > c.getActualMaximum(Calendar.DAY_OF_MONTH)) return null
        c.set(Calendar.DAY_OF_MONTH, day)
        return c.timeInMillis
    }

    fun startOfDay(at: Long): Long = Calendar.getInstance().apply {
        timeInMillis = at
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun dayKey(at: Long): String = Calendar.getInstance().apply { timeInMillis = at }.let {
        "%04d-%02d-%02d".format(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
    }

    /** "today", "tomorrow", "Sat", "12 Nov". */
    fun dueLabel(dueAt: Long, now: Long): String {
        val days = ((startOfDay(dueAt) - startOfDay(now)) / (24 * 60 * 60_000L)).toInt()
        val c = Calendar.getInstance().apply { timeInMillis = dueAt }
        return when {
            days <= 0 -> "today"
            days == 1 -> "tomorrow"
            days < 7 -> c.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.SHORT, Locale.ENGLISH) ?: "soon"
            else -> "${c.get(Calendar.DAY_OF_MONTH)} ${c.getDisplayName(Calendar.MONTH, Calendar.SHORT, Locale.ENGLISH)}"
        }
    }
}
