package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.data.BudgetData
import com.vkpdeveloper.ftw.data.FixedPayment
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.AppCurrency
import com.vkpdeveloper.ftw.finance.BudgetReminderScheduler
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.MonthlySpendReportGenerator
import com.vkpdeveloper.ftw.finance.MonthlySpendReportReceiver
import com.vkpdeveloper.ftw.finance.Subscription
import com.vkpdeveloper.ftw.finance.SubscriptionReminderScheduler
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** What the spending tracker needs before it can see payments. */
private val TRACKER_CAPABILITIES = listOf(
    PermissionStatus.Capability.SMS,
    PermissionStatus.Capability.OVERLAY,
    PermissionStatus.Capability.NOTIFICATION_LISTENER,
    PermissionStatus.Capability.BATTERY_OPTIMIZATION,
)

private const val BREAKDOWN_LIMIT = 5

fun formatAmount(value: Double): String {
    val rounded = value.roundToLong()
    val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(abs(rounded))
    return "${if (rounded < 0) "-" else ""}${CurrencyController.symbol}$grouped"
}

fun formatPercent(fraction: Double): String = "${(fraction * 100.0).roundToLong()}%"

internal fun nextDueDate(debitDay: Int): String {
    val cal = Calendar.getInstance()
    if (debitDay <= cal.get(Calendar.DAY_OF_MONTH)) cal.add(Calendar.MONTH, 1)
    cal.set(Calendar.DAY_OF_MONTH, debitDay.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
    return "Due ${SimpleDateFormat("d MMM", Locale.getDefault()).format(cal.time)}"
}

/** Budget figures every finance page shares. Read fresh on each call. */
private class Plan(prefs: Prefs, subscriptions: List<Subscription>) {
    val income = prefs.budgetIncome
    val investment = prefs.budgetInvestment
    val rent = prefs.budgetRent
    val fixed = BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson)
    val subscriptionsTotal = subscriptions.filter { !it.deleted }.sumOf { it.amount }
    val fixedTotal = BudgetData.totalFixedPayments(fixed) + subscriptionsTotal
    val spendable = income - investment - rent - fixedTotal
}

@Composable
private fun BigAmount(value: Double, modifier: Modifier = Modifier) {
    val privacyOn by LocalPrivacyMode.current
    FtwText(text = formatAmount(value), style = bigNumberStyle(), maxLines = 1, modifier = modifier.privacyBlur(privacyOn))
}

@Composable
private fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    FtwText(text = text, style = subStyle(), color = dimColor(), modifier = modifier)
}

// ---------------------------------------------------------------- Overview

@Composable
fun FinancePage(
    prefs: Prefs,
    onBack: () -> Unit,
    onOpen: (SettingsPane) -> Unit,
) {
    val context = LocalContext.current
    val dao = remember { SpentsDatabase.getInstance(context).spentsDao() }
    val monthStart = SpentsCalendar.thisMonthStart()
    val monthEnd = SpentsCalendar.thisMonthEnd()
    val made by remember { dao.observeMonthlyIncome(monthStart, monthEnd) }.collectAsState(0.0)
    val invested by remember { dao.observeMonthlyInvestment(monthStart, monthEnd) }.collectAsState(0.0)
    val spent by remember { dao.observeRangeSpend(monthStart, monthEnd) }.collectAsState(0.0)
    val week = remember { SpentsCalendar.currentRange(SpentsCalendar.Period.WEEK) }
    val weekSpent by remember { dao.observeRangeSpend(week.start, week.end) }.collectAsState(0.0)
    // Null once loaded means nothing was ever logged; "" while the first read is pending.
    val earliestDay by remember { dao.observeEarliestDay() }.collectAsState("")
    // Null until first read. What counts them in stays blank until then.
    var subs by remember { mutableStateOf(SubscriptionStore.lastActive) }
    LaunchedEffect(Unit) { subs = SubscriptionStore.loadActive(context) }
    val plan = remember(subs) { Plan(prefs, subs.orEmpty()) }
    val missing = TRACKER_CAPABILITIES.filterNot { PermissionStatus.isGranted(context, prefs, it) }
    val privacyMode = LocalPrivacyMode.current
    var privacy by remember { mutableStateOf(prefs.privacyMode) }

    SettingsPage(title = "Finance", onBack = onBack) {
        if (plan.income > 0.0) {
            SnapshotCard(
                month = SpentsCalendar.currentRange(SpentsCalendar.Period.MONTH).label,
                spent = spent,
                invested = invested,
                spendable = plan.spendable,
                spendableKnown = subs != null,
                income = max(plan.income, made),
                onClick = { onOpen(SettingsPane.SPENDING) },
            )
            SettingsCard {
                ValueRow(
                    "Income this month",
                    formatAmount(if (made > 0.0) made else plan.income),
                    subtitle = if (made <= 0.0) "Planned, nothing in yet" else null,
                    amount = true,
                )
                ValueRow(
                    "Invested this month",
                    formatAmount(invested),
                    subtitle = if (plan.investment > 0.0) {
                        val gap = plan.investment - invested
                        if (gap > 0) "${formatAmount(gap)} to go" else "Target reached"
                    } else null,
                    amount = true,
                )
            }
        }

        if (missing.isNotEmpty()) {
            SettingsCard {
                ActionRow(
                    "Spending tracker",
                    "Turn on",
                    subtitle = "${TRACKER_CAPABILITIES.size - missing.size} of ${TRACKER_CAPABILITIES.size} ready",
                ) { onOpen(SettingsPane.SPEND_WIZARD) }
            }
        }

        SettingsCard {
            // Before income is set, Budget is the one way in to the plan, so it leads with Set up.
            if (plan.income <= 0.0) {
                ActionRow("Budget", "Set up", subtitle = "Add your income to see where it goes") { onOpen(SettingsPane.BUDGET) }
            }
            // Only an empty history with no finance folder and no tracker sends Spending to the wizard.
            // With a folder chosen, the Spending page syncs it on open even while Room is still empty.
            val notTracking = earliestDay == null && missing.isNotEmpty() &&
                !PermissionStatus.isGranted(context, prefs, Capability.FINANCE_FOLDER)
            NavRow(
                "Spending",
                value = when {
                    earliestDay != null -> "${formatAmount(weekSpent)} this week"
                    notTracking -> "Not tracking yet"
                    else -> "Nothing logged yet"
                },
            ) { onOpen(if (notTracking) SettingsPane.SPEND_WIZARD else SettingsPane.SPENDING) }
            if (plan.income > 0.0) {
                NavRow("Budget", value = if (subs == null) null else "${formatAmount(plan.spendable)} free") { onOpen(SettingsPane.BUDGET) }
            }
            NavRow(
                "Subscriptions",
                value = subs?.takeIf { it.isNotEmpty() }?.let { "${it.size} · ${formatAmount(plan.subscriptionsTotal)}" },
            ) { onOpen(SettingsPane.SUBSCRIPTIONS) }
            NavRow("Currency", value = "${CurrencyController.symbol} ${CurrencyController.selected.code}") {
                onOpen(SettingsPane.CURRENCY)
            }
        }

        SettingsCard {
            SwitchRow("Hide amounts", privacy, subtitle = "Blur money values until you tap them") {
                prefs.privacyMode = it
                privacyMode.value = it
                privacy = it
            }
        }
    }
}

@Composable
private fun SnapshotCard(
    month: String,
    spent: Double,
    invested: Double,
    spendable: Double,
    spendableKnown: Boolean,
    income: Double,
    onClick: () -> Unit,
) {
    val privacyOn by LocalPrivacyMode.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp)
            .cardSurface()
            .clickable(onClick = onClick)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallLabel("Spent in $month", Modifier.weight(1f))
            if (spendable > 0 && spendableKnown) {
                val left = spendable - spent
                SmallLabel(
                    if (left >= 0) "${formatAmount(left)} left" else "${formatAmount(-left)} over",
                    Modifier.privacyBlur(privacyOn),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        BigAmount(spent)
        if (spendable > 0) {
            // Empty keeps the line's height, so the card doesn't grow once it is known.
            SmallLabel(if (spendableKnown) "of ${formatAmount(spendable)} to spend" else "", Modifier.privacyBlur(privacyOn))
        }
        Spacer(Modifier.height(16.dp))
        // One bar for the month's income: invested (dim) then spent (bright).
        val investedPart = if (income > 0) (invested / income).toFloat().coerceIn(0f, 1f) else 0f
        val spentPart = if (income > 0) (spent / income).toFloat().coerceIn(0f, 1f - investedPart) else 0f
        val rest = (1f - investedPart - spentPart).coerceAtLeast(0f)
        Row(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape)
                .background(dimInk(0.14f, 0.24f)),
        ) {
            if (investedPart > 0f) Box(Modifier.fillMaxHeight().weight(investedPart).background(dimColor()))
            if (spentPart > 0f) Box(Modifier.fillMaxHeight().weight(spentPart).background(FtwTheme.colors.primary))
            if (rest > 0f) Spacer(Modifier.weight(rest))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Legend(FtwTheme.colors.primary, "Spent")
            Legend(dimColor(), "Invested")
            Legend(dimInk(0.14f, 0.24f), "Left of income")
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        SmallLabel(label)
    }
}

// ---------------------------------------------------------------- Spending

private val PERIODS = listOf(
    SpentsCalendar.Period.DAY to "Day",
    SpentsCalendar.Period.WEEK to "Week",
    SpentsCalendar.Period.MONTH to "Month",
)

@Composable
fun SpendingPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { SpentsDatabase.getInstance(context).spentsDao() }
    var periodIndex by rememberSaveable { mutableIntStateOf(1) }
    val period = PERIODS[periodIndex].first
    var range by remember(period) { mutableStateOf(SpentsCalendar.currentRange(period)) }
    var byMerchant by rememberSaveable { mutableStateOf(false) }
    var showAll by remember(range, byMerchant) { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "SPENTS_SYNC_KICKOFF",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SpentsSyncWorker>().build(),
        )
    }
    val earliest by remember { dao.observeEarliestDay() }.collectAsState(null)
    val total by remember(range) { dao.observeRangeSpend(range.start, range.end) }.collectAsState(0.0)
    val previous by remember(range) {
        val prev = SpentsCalendar.previousRange(period, range)
        dao.observeRangeSpend(prev.start, prev.end)
    }.collectAsState(0.0)
    val merchants by remember(range) { dao.observeRangeByMerchant(range.start, range.end) }.collectAsState(emptyList())
    val categories by remember(range) { dao.observeRangeByCategory(range.start, range.end) }.collectAsState(emptyList())
    val recent by remember(range) { dao.observeRangeRecent(range.start, range.end, 8) }.collectAsState(emptyList())

    SettingsPage(title = "Spending", onBack = onBack) {
        Segmented(PERIODS.map { it.second }, periodIndex) { periodIndex = it }

        val canBack = earliest?.let { it < range.start } ?: false
        val canForward = range.start < SpentsCalendar.currentRange(period).start
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Arrow("‹", canBack) { range = SpentsCalendar.shiftRange(period, range, -1) }
            FtwText(range.label, style = subStyle(), color = dimColor(), textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Arrow("›", canForward) { range = SpentsCalendar.shiftRange(period, range, 1) }
        }
        Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BigAmount(total)
            if (previous > 0.0) {
                val change = (total - previous) / previous
                val pct = abs(change * 100).roundToLong()
                if (pct > 0) SmallLabel("${if (change > 0) "↑" else "↓"} $pct% vs ${SpentsCalendar.previousLabel(period)}")
            }
        }

        Segmented(listOf("Category", "Merchant"), if (byMerchant) 1 else 0) { byMerchant = it == 1 }
        Spacer(Modifier.height(12.dp))
        val rows = if (byMerchant) {
            merchants.map { it.merchant.ifBlank { "Unknown" } to it.total }
        } else {
            categories.map { it.category.ifBlank { "Other" } to it.total }
        }
        if (rows.isEmpty()) {
            SettingsNote("No payments in this period.")
        } else {
            val top = rows.first().second.takeIf { it > 0 } ?: 1.0
            SettingsCard {
                rows.take(if (showAll) rows.size else BREAKDOWN_LIMIT).forEach { (label, amount) ->
                    BarRow(label, formatAmount(amount), (amount / top).toFloat())
                }
                val hidden = rows.size - BREAKDOWN_LIMIT
                if (hidden > 0) {
                    SettingsItem(if (showAll) "Show less" else "$hidden more", titleColor = dimColor(), onClick = { showAll = !showAll })
                }
            }
        }

        if (recent.isNotEmpty()) {
            SettingsCard(label = "Recent") {
                recent.forEach { payment ->
                    ValueRow(
                        payment.merchant.ifBlank { "Unknown" },
                        formatAmount(payment.amount),
                        subtitle = listOf(payment.category, shortDay(payment.day)).filter { it.isNotBlank() }.joinToString(" · "),
                        amount = true,
                    )
                }
            }
        }

        SettingsCard {
            ActionRow("Last month's report", "Make") {
                scope.launch {
                    context.showToast("Making report")
                    val result = withContext(Dispatchers.IO) { MonthlySpendReportGenerator(context).generatePreviousMonth() }
                    if (result == null) {
                        context.showToast("Couldn't make the report")
                    } else {
                        MonthlySpendReportReceiver.showReportNotification(context, result)
                        context.showToast("Saved ${result.fileName}")
                    }
                }
            }
        }
    }
}

@Composable
private fun Arrow(glyph: String, enabled: Boolean, onClick: () -> Unit) {
    FtwText(
        text = glyph,
        style = FtwTheme.typography.textMedium,
        color = if (enabled) FtwTheme.colors.primary else FtwTheme.colors.primary.copy(alpha = 0.2f),
        modifier = Modifier
            .clip(CircleShape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

private fun shortDay(isoDay: String): String = runCatching {
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDay) ?: return isoDay
    SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(date)
}.getOrDefault(isoDay)

// ---------------------------------------------------------------- Budget

private sealed interface BudgetEdit {
    data class Amount(val title: String, val current: Double, val note: String? = null, val save: (Double) -> Unit) : BudgetEdit
    data class Payment(val existing: FixedPayment?) : BudgetEdit
    data object ReminderDay : BudgetEdit
}

@Composable
fun BudgetPage(
    prefs: Prefs,
    onEnable: EnableCapability,
    onBack: () -> Unit,
    onOpenSubscriptions: () -> Unit,
) {
    val context = LocalContext.current
    val dao = remember { SpentsDatabase.getInstance(context).spentsDao() }
    var version by remember { mutableIntStateOf(0) }
    var subs by remember { mutableStateOf(SubscriptionStore.lastActive) }
    LaunchedEffect(version) { subs = SubscriptionStore.loadActive(context) }
    val plan = remember(version, subs) { Plan(prefs, subs.orEmpty()) }
    var edit by remember { mutableStateOf<BudgetEdit?>(null) }
    val monthStart = SpentsCalendar.thisMonthStart()
    val monthEnd = SpentsCalendar.thisMonthEnd()
    val invested by remember { dao.observeMonthlyInvestment(monthStart, monthEnd) }.collectAsState(0.0)
    val savedFromPayments by remember { dao.observeMonthlySavings(monthStart, monthEnd) }.collectAsState(0.0)
    val savedByHand = remember(version) { savingsEntries(prefs.savingsEntriesJson).sumOf { it.optDouble("amount", 0.0) } }
    var reminderOn by remember { mutableStateOf(prefs.budgetReminderEnabled) }
    fun turnOnReminder() {
        prefs.budgetReminderEnabled = true
        BudgetReminderScheduler.schedule(context)
        reminderOn = true
    }
    // Set while the user answers the notification ask, so the reminder turns on once allowed.
    var waitingForAccess by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (waitingForAccess && PermissionStatus.isGranted(context, prefs, Capability.POST_NOTIFICATIONS)) turnOnReminder()
        waitingForAccess = false
    }
    val privacyOn by LocalPrivacyMode.current

    fun share(value: Double) = if (plan.income > 0) formatPercent(value / plan.income) + " of income" else null
    fun saveFixed(list: List<FixedPayment>) {
        prefs.budgetFixedPaymentsJson = BudgetData.fixedPaymentsToJson(list.toMutableList())
        version++
    }

    SettingsPage(title = "Budget", onBack = onBack) {
        // The totals count subscriptions in, so nothing shows until those are read.
        if (subs == null) return@SettingsPage
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp)
                .cardSurface()
                .padding(20.dp),
        ) {
            SmallLabel("Free to spend each month")
            Spacer(Modifier.height(6.dp))
            BigAmount(plan.spendable)
            share(plan.spendable)?.let { SmallLabel(it, Modifier.privacyBlur(privacyOn)) }
        }

        SettingsCard(label = "Plan") {
            ValueRow("Income", formatAmount(plan.income), amount = true) {
                edit = BudgetEdit.Amount("Income", plan.income) { prefs.budgetIncome = it }
            }
            ValueRow(
                "Investment",
                formatAmount(plan.investment),
                subtitle = "${formatAmount(invested)} in so far",
                amount = true,
            ) {
                edit = BudgetEdit.Amount("Investment", plan.investment, "What you put away each month") { prefs.budgetInvestment = it }
            }
            ValueRow("Rent", formatAmount(plan.rent), subtitle = share(plan.rent), amount = true) {
                edit = BudgetEdit.Amount("Rent", plan.rent) { prefs.budgetRent = it }
            }
        }

        SettingsCard(label = "Fixed payments · ${formatAmount(plan.fixedTotal)}") {
            plan.fixed.forEach { payment ->
                ValueRow(
                    payment.label.ifBlank { "Payment" },
                    formatAmount(payment.amount),
                    subtitle = share(payment.amount),
                    amount = true,
                ) { edit = BudgetEdit.Payment(payment) }
            }
            if (plan.subscriptionsTotal > 0) {
                NavRow("Subscriptions", value = formatAmount(plan.subscriptionsTotal), onClick = onOpenSubscriptions)
            }
            AddRow("Add payment") { edit = BudgetEdit.Payment(null) }
        }

        val goal = prefs.savingsGoal
        val saved = savedByHand + savedFromPayments
        SettingsCard(label = "Savings goal") {
            ValueRow("Goal", if (goal > 0) formatAmount(goal) else "Set", amount = goal > 0) {
                edit = BudgetEdit.Amount("Savings goal", goal) { prefs.savingsGoal = it }
            }
            if (goal > 0) {
                val progress = (saved / goal).coerceIn(0.0, 1.0).toFloat()
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    Row {
                        SmallLabel("${formatAmount(saved)} saved", Modifier.weight(1f).privacyBlur(privacyOn))
                        SmallLabel("${(progress * 100).toInt()}%")
                    }
                    Spacer(Modifier.height(10.dp))
                    ProgressBar(progress, height = 6.dp)
                }
                AddRow("Add savings") {
                    edit = BudgetEdit.Amount("Add savings", 0.0) { amount ->
                        if (amount > 0) {
                            val entries = runCatching { JSONArray(prefs.savingsEntriesJson) }.getOrDefault(JSONArray())
                            entries.put(
                                JSONObject()
                                    .put("amount", amount)
                                    .put("date", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())),
                            )
                            prefs.savingsEntriesJson = entries.toString()
                        }
                    }
                }
            }
        }

        SettingsCard(label = "Reminder") {
            SwitchRow("Investment reminder", reminderOn, subtitle = "A monthly nudge to invest first") { on ->
                if (!on) {
                    prefs.budgetReminderEnabled = false
                    BudgetReminderScheduler.cancel(context)
                    reminderOn = false
                    return@SwitchRow
                }
                if (PermissionStatus.isGranted(context, prefs, Capability.POST_NOTIFICATIONS)) {
                    turnOnReminder()
                } else {
                    waitingForAccess = true
                    onEnable(Capability.POST_NOTIFICATIONS, "So CalmOS can send your monthly reminder to invest.")
                }
            }
            // Only matters while the reminder is on, so it stays dim and still until then.
            Box(Modifier.alpha(if (reminderOn) 1f else 0.4f)) {
                ValueRow(
                    "Day of month",
                    prefs.budgetReminderDay.toString(),
                    onClick = if (reminderOn) ({ edit = BudgetEdit.ReminderDay }) else null,
                )
            }
        }
    }

    when (val e = edit) {
        is BudgetEdit.Amount -> EditValueSheet(
            title = e.title,
            initial = if (e.current > 0) e.current.roundToLong().toString() else "",
            number = true,
            prefix = CurrencyController.symbol,
            hint = "0",
            note = e.note,
            onDismiss = { edit = null },
            onSave = {
                e.save((it.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0))
                edit = null
                version++
            },
        )
        is BudgetEdit.Payment -> PaymentSheet(
            title = if (e.existing == null) "Add payment" else "Edit payment",
            name = e.existing?.label.orEmpty(),
            amount = e.existing?.amount ?: 0.0,
            onDismiss = { edit = null },
            onRemove = e.existing?.let { existing -> { saveFixed(plan.fixed.filterNot { it.id == existing.id }); edit = null } },
            onSave = { name, amount, _ ->
                val existing = e.existing
                saveFixed(
                    if (existing == null) {
                        plan.fixed + FixedPayment(System.currentTimeMillis(), name, amount)
                    } else {
                        plan.fixed.map { if (it.id == existing.id) it.copy(label = name, amount = amount) else it }
                    },
                )
                edit = null
            },
        )
        BudgetEdit.ReminderDay -> EditValueSheet(
            title = "Reminder day",
            initial = prefs.budgetReminderDay.toString(),
            number = true,
            note = "Day 1 to 28",
            onDismiss = { edit = null },
            onSave = {
                prefs.budgetReminderDay = (it.toIntOrNull() ?: 1).coerceIn(1, 28)
                if (prefs.budgetReminderEnabled) {
                    BudgetReminderScheduler.cancel(context)
                    BudgetReminderScheduler.schedule(context)
                }
                edit = null
                version++
            },
        )
        null -> Unit
    }
}

private fun savingsEntries(json: String): List<JSONObject> {
    val arr = runCatching { JSONArray(json) }.getOrDefault(JSONArray())
    return (0 until arr.length()).map { arr.getJSONObject(it) }
}

/** Name, amount and (for subscriptions) the day it's charged. */
@Composable
private fun PaymentSheet(
    title: String,
    name: String,
    amount: Double,
    onDismiss: () -> Unit,
    onSave: (name: String, amount: Double, day: Int) -> Unit,
    onRemove: (() -> Unit)? = null,
    day: Int? = null,
) {
    val context = LocalContext.current
    var nameText by remember { mutableStateOf(name) }
    var amountText by remember { mutableStateOf(if (amount > 0) amount.roundToLong().toString() else "") }
    var dayText by remember { mutableStateOf(day?.toString().orEmpty()) }
    FtwSheet(onDismiss = onDismiss, title = title) {
        SheetField(nameText, { nameText = it }, hint = "Name")
        SheetField(amountText, { amountText = it }, hint = "Amount (${CurrencyController.symbol})", number = true)
        if (day != null) SheetField(dayText, { dayText = it.filter(Char::isDigit).take(2) }, hint = "Day of month (1 to 28)", number = true)
        PopupButtons(
            ghost = if (onRemove != null) "Remove" else "Cancel",
            solid = "Save",
            onGhost = onRemove ?: onDismiss,
        ) {
            val value = amountText.toDoubleOrNull() ?: 0.0
            if (nameText.isBlank() || value <= 0) {
                context.showToast("Add a name and an amount")
            } else {
                onSave(nameText.trim(), value, (dayText.toIntOrNull() ?: 1).coerceIn(1, 28))
            }
        }
    }
}

// ---------------------------------------------------------------- Subscriptions

@Composable
fun SubscriptionsPage(onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    var version by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(SubscriptionStore.lastActive) }
    LaunchedEffect(version) { loaded = SubscriptionStore.loadActive(context) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Subscription?>(null) }

    SettingsPage(title = "Subscriptions", onBack = onBack) {
        val subs = loaded ?: return@SettingsPage
        SettingsCard(label = if (subs.isEmpty()) null else "${formatAmount(subs.sumOf { it.amount })} a month") {
            subs.sortedBy { it.debitDay }.forEach { sub ->
                ValueRow(
                    sub.name,
                    formatAmount(sub.amount),
                    subtitle = nextDueDate(sub.debitDay),
                    amount = true,
                    onClick = { removing = sub },
                    onLongClick = { removing = sub },
                )
            }
            AddRow("Add subscription") { adding = true }
        }
        SettingsNote("You get a reminder on the day each one is charged.")
    }

    if (adding) {
        PaymentSheet(
            title = "Add subscription",
            name = "",
            amount = 0.0,
            day = 1,
            onDismiss = { adding = false },
            onSave = { name, amount, day ->
                SubscriptionStore.edit {
                    SubscriptionStore.addSubscription(appContext, name, amount, day)
                    SubscriptionReminderScheduler.schedule(appContext)
                }
                adding = false
                version++
                onEnable(Capability.POST_NOTIFICATIONS, "So CalmOS can remind you on the day each subscription is charged.")
            },
        )
    }
    removing?.let { sub ->
        FtwSheet(onDismiss = { removing = null }, title = sub.name) {
            SheetText("${formatAmount(sub.amount)} a month, ${nextDueDate(sub.debitDay).lowercase()}. Removing keeps its history.")
            SheetAction("Remove", onClick = {
                SubscriptionStore.edit { SubscriptionStore.deleteSubscription(appContext, sub.id) }
                removing = null
                version++
            })
        }
    }
}

// ---------------------------------------------------------------- Currency

@Composable
fun CurrencyPage(prefs: Prefs, onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val current = CurrencyController.selected
    val shown = remember(query) {
        val q = query.trim().lowercase()
        val matches = if (q.isEmpty()) AppCurrency.ALL
        else AppCurrency.ALL.filter { q in it.code.lowercase() || q in it.displayName.lowercase() }
        // Current one on top; picking doesn't reorder because the list is
        // only rebuilt when the search changes.
        matches.sortedBy { it.code != current.code }
    }
    SettingsPage(title = "Currency", onBack = onBack) {
        SettingsNote("Only the symbol changes. Saved amounts stay as they are.")
        SheetField(query, { query = it }, hint = "Search")
        Spacer(Modifier.height(10.dp))
        SettingsCard {
            shown.forEach { currency ->
                val selected = currency.code == current.code
                SettingsItem(
                    title = "${currency.symbol}  ${currency.displayName}",
                    onClick = {
                        CurrencyController.select(prefs, currency)
                        query = ""
                    },
                ) {
                    FtwText(
                        text = if (selected) "✓" else currency.code,
                        style = rowStyle(),
                        color = if (selected) FtwTheme.colors.primary else dimColor(),
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}
