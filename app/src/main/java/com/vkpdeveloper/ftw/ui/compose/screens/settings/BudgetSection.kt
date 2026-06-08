package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.BudgetData
import com.vkpdeveloper.ftw.data.FixedPayment
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.BudgetReminderScheduler
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BudgetSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    notificationPermissionLauncher: ActivityResultLauncher<String>,
) {
    val context = LocalContext.current
    var refreshKey by remember { mutableStateOf(0) }
    var showAiPicker by remember { mutableStateOf(false) }
    var pendingAiUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val spentsDao = remember { SpentsDatabase.getInstance(context).spentsDao() }
    var monthlyInvested by remember { mutableStateOf(0.0) }
    var monthlySavedFromTransactions by remember { mutableStateOf(0.0) }

    // Read budget state
    val income = prefs.budgetIncome
    val investment = prefs.budgetInvestment
    val rent = prefs.budgetRent
    val fixedPayments = remember(refreshKey) {
        BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson).toMutableList()
    }
    val fixedTotal = BudgetData.totalFixedPayments(fixedPayments)
    val subscriptionsTotal = remember(refreshKey) {
        SubscriptionStore.read(context).filter { !it.deleted }.sumOf { it.amount }
    }
    val totalFixedPayments = fixedTotal + subscriptionsTotal
    val left = income - investment - rent - totalFixedPayments
    val safeIncome = if (income > 0.0) income else 0.0

    LaunchedEffect(Unit) {
        spentsDao.observeMonthlyInvestment(
            SpentsCalendar.thisMonthStart(),
            SpentsCalendar.thisMonthEnd(),
        ).collect { monthlyInvested = it }
    }

    LaunchedEffect(Unit) {
        spentsDao.observeMonthlySavings(
            SpentsCalendar.thisMonthStart(),
            SpentsCalendar.thisMonthEnd(),
        ).collect { monthlySavedFromTransactions = it }
    }

    fun pctText(value: Double): String {
        if (safeIncome <= 0.0) return ""
        return formatPercent(value / safeIncome)
    }

    fun showAmountDialog(title: String, current: Double, onSave: (Double) -> Unit) {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = context.getString(R.string.budget_amount_hint)
            if (current > 0.0) setText(current.roundToLong().toString())
            setSelection(text.length)
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val px = (20 * context.resources.displayMetrics.density).toInt()
            setPadding(px, (12 * context.resources.displayMetrics.density).toInt(), px, 0)
            addView(input)
        }
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                val value = input.text.toString().trim().toDoubleOrNull() ?: 0.0
                onSave(value.coerceAtLeast(0.0))
            }
            .setNegativeButton(R.string.budget_cancel, null)
            .show()
    }

    fun showFixedPaymentDialog(existing: FixedPayment?) {
        val labelInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            hint = context.getString(R.string.budget_label_hint)
            existing?.let { setText(it.label) }
        }
        val amountInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = context.getString(R.string.budget_amount_hint)
            existing?.let { if (it.amount > 0.0) setText(it.amount.roundToLong().toString()) }
        }
        val dp = context.resources.displayMetrics.density
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(labelInput)
            addView(amountInput, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() })
        }
        val builder = AlertDialog.Builder(context)
            .setTitle(if (existing == null) R.string.budget_add_fixed_payment else R.string.budget_save)
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                val label = labelInput.text.toString().trim()
                val amount = amountInput.text.toString().trim().toDoubleOrNull() ?: 0.0
                if (label.isBlank() || amount <= 0.0) {
                    context.showToast(context.getString(R.string.budget_label_hint))
                    return@setPositiveButton
                }
                if (existing == null) {
                    fixedPayments.add(FixedPayment(System.currentTimeMillis(), label, amount))
                } else {
                    val idx = fixedPayments.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) fixedPayments[idx] = existing.copy(label = label, amount = amount)
                }
                prefs.budgetFixedPaymentsJson = BudgetData.fixedPaymentsToJson(fixedPayments)
                refreshKey++
            }
            .setNegativeButton(R.string.budget_cancel, null)
        if (existing != null) {
            builder.setNeutralButton(R.string.budget_remove) { _, _ ->
                fixedPayments.removeAll { it.id == existing.id }
                prefs.budgetFixedPaymentsJson = BudgetData.fixedPaymentsToJson(fixedPayments)
                refreshKey++
            }
        }
        builder.show()
    }

    fun showAddSubscriptionDialog() {
        val dp = context.resources.displayMetrics.density
        val nameInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            hint = "Name (e.g. Netflix)"
        }
        val amountInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = context.getString(R.string.budget_amount_hint)
        }
        val dayPicker = NumberPicker(context).apply {
            minValue = 1; maxValue = 28; value = 1; wrapSelectorWheel = true
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val px = (20 * dp).toInt()
            setPadding(px, (12 * dp).toInt(), px, 0)
            addView(nameInput)
            addView(amountInput, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() })
            addView(dayPicker, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() })
        }
        AlertDialog.Builder(context)
            .setTitle("Add subscription")
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                val name = nameInput.text.toString().trim()
                val amount = amountInput.text.toString().trim().toDoubleOrNull() ?: 0.0
                if (name.isBlank() || amount <= 0.0) return@setPositiveButton
                SubscriptionStore.addSubscription(context, name, amount, dayPicker.value)
                com.vkpdeveloper.ftw.finance.SubscriptionReminderScheduler.schedule(context)
                refreshKey++
            }
            .setNegativeButton(R.string.budget_cancel, null)
            .show()
    }

    fun toggleBudgetReminder() {
        if (prefs.budgetReminderEnabled) {
            prefs.budgetReminderEnabled = false
            BudgetReminderScheduler.cancel(context)
            refreshKey++
            context.showToast(context.getString(R.string.budget_reminder_disabled))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        prefs.budgetReminderEnabled = true
        BudgetReminderScheduler.schedule(context)
        refreshKey++
        context.showToast(context.getString(R.string.budget_reminder_enabled))
    }

    fun showReminderDayDialog() {
        val dp = context.resources.displayMetrics.density
        val picker = NumberPicker(context).apply {
            minValue = 1; maxValue = 28
            value = prefs.budgetReminderDay.coerceIn(1, 28)
            wrapSelectorWheel = true
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(picker)
        }
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.budget_pick_day))
            .setView(container)
            .setPositiveButton(R.string.budget_save) { _, _ ->
                prefs.budgetReminderDay = picker.value
                if (prefs.budgetReminderEnabled) {
                    BudgetReminderScheduler.cancel(context)
                    BudgetReminderScheduler.schedule(context)
                }
                refreshKey++
            }
            .setNegativeButton(R.string.budget_cancel, null)
            .show()
    }

    AccordionSection(
        title = context.getString(R.string.budget_planning),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        // Income
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    showAmountDialog(context.getString(R.string.budget_income), income) {
                        prefs.budgetIncome = it; refreshKey++
                    }
                }
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            val privacyOn by LocalPrivacyMode.current
            FtwText(text = context.getString(R.string.budget_income), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart))
            FtwText(text = formatAmount(income), style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).privacyBlur(privacyOn))
        }

        // Investment
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier.fillMaxWidth()
                    .clickable {
                        showAmountDialog(context.getString(R.string.budget_investment), investment) {
                            prefs.budgetInvestment = it; refreshKey++
                        }
                    }
                    .padding(top = 8.dp, bottom = 2.dp, start = 8.dp, end = 8.dp)
            ) {
                val privacyOn by LocalPrivacyMode.current
                Row(modifier = Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                    FtwText(text = context.getString(R.string.budget_investment), style = FtwTheme.typography.textSmall)
                    Spacer(Modifier.width(6.dp))
                    FtwText(text = pctText(investment), style = FtwTheme.typography.textSmallBold, color = FtwTheme.colors.primaryTrans80, modifier = Modifier.privacyBlur(privacyOn))
                }
                FtwText(text = formatAmount(investment), style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).privacyBlur(privacyOn))
            }
            val privacyOn by LocalPrivacyMode.current
            val investmentDelta = investment - monthlyInvested
            val investmentProgressText = when {
                investment <= 0.0 -> "${formatAmount(monthlyInvested)} invested this month"
                investmentDelta > 0.0 -> "${formatAmount(monthlyInvested)} invested this month · ${formatAmount(investmentDelta)} left"
                investmentDelta < 0.0 -> "${formatAmount(monthlyInvested)} invested this month · ${formatAmount(-investmentDelta)} over"
                else -> "${formatAmount(monthlyInvested)} invested this month · target met"
            }
            FtwText(
                text = investmentProgressText,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier
                    .padding(start = 8.dp, end = 8.dp, bottom = 6.dp)
                    .privacyBlur(privacyOn),
            )
        }

        // Rent
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    showAmountDialog(context.getString(R.string.budget_rent), rent) {
                        prefs.budgetRent = it; refreshKey++
                    }
                }
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            val privacyOn by LocalPrivacyMode.current
            Row(modifier = Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                FtwText(text = context.getString(R.string.budget_rent), style = FtwTheme.typography.textSmall)
                Spacer(Modifier.width(6.dp))
                FtwText(text = pctText(rent), style = FtwTheme.typography.textSmallBold, color = FtwTheme.colors.primaryTrans80, modifier = Modifier.privacyBlur(privacyOn))
            }
            FtwText(text = formatAmount(rent), style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).privacyBlur(privacyOn))
        }

        // Fixed payments header
        FtwText(
            text = context.getString(R.string.budget_fixed_payments),
            style = FtwTheme.typography.textSmall,
            modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp),
        )

        // Fixed payment rows
        if (fixedPayments.isEmpty()) {
            FtwText(
                text = context.getString(R.string.budget_long_press_to_remove),
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
            )
        } else {
            fixedPayments.forEach { payment ->
                FixedPaymentRow(
                    payment = payment,
                    income = safeIncome,
                    onClick = { showFixedPaymentDialog(payment) },
                    onLongClick = {
                        fixedPayments.removeAll { it.id == payment.id }
                        prefs.budgetFixedPaymentsJson = BudgetData.fixedPaymentsToJson(fixedPayments)
                        refreshKey++
                    },
                )
            }
        }

        // Subscriptions as single fixed row
        if (subscriptionsTotal > 0.0) {
            val privacyOn by LocalPrivacyMode.current
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FtwText(text = "Subscriptions", style = FtwTheme.typography.textSmall)
                Spacer(Modifier.width(6.dp))
                FtwText(text = pctText(subscriptionsTotal), style = FtwTheme.typography.textSmallBold, color = FtwTheme.colors.primaryTrans80, modifier = Modifier.privacyBlur(privacyOn))
                Spacer(Modifier.weight(1f))
                FtwText(text = formatAmount(subscriptionsTotal), style = FtwTheme.typography.textSmallBold, modifier = Modifier.privacyBlur(privacyOn))
            }
        }

        val fixedPrivacyOn by LocalPrivacyMode.current
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(text = "Total fixed payments", style = FtwTheme.typography.textSmallBold)
            Spacer(Modifier.width(6.dp))
            FtwText(
                text = pctText(totalFixedPayments),
                style = FtwTheme.typography.textSmallBold,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.privacyBlur(fixedPrivacyOn),
            )
            Spacer(Modifier.weight(1f))
            FtwText(
                text = formatAmount(totalFixedPayments),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.privacyBlur(fixedPrivacyOn),
            )
        }

        // Add fixed payment
        FtwText(
            text = context.getString(R.string.budget_add_fixed_payment),
            style = FtwTheme.typography.textSmallBold,
            modifier = Modifier
                .clickable { showFixedPaymentDialog(null) }
                .padding(start = 8.dp, top = 4.dp, bottom = 8.dp, end = 8.dp),
        )

        SectionDivider()

        // Money left
        Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            val privacyOn by LocalPrivacyMode.current
            Row(modifier = Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                FtwText(text = context.getString(R.string.budget_money_left), style = FtwTheme.typography.textSmall)
                Spacer(Modifier.width(6.dp))
                FtwText(text = pctText(left), style = FtwTheme.typography.textSmallBold, color = FtwTheme.colors.primaryTrans80, modifier = Modifier.privacyBlur(privacyOn))
            }
            FtwText(text = formatAmount(left), style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).privacyBlur(privacyOn))
        }

        SectionDivider()

        // Savings goal
        val savingsGoal = remember(refreshKey) { prefs.savingsGoal }
        val savingsEntries = remember(refreshKey) { parseSavingsEntries(prefs.savingsEntriesJson) }
        val manualSaved = savingsEntries.sumOf { it.optDouble("amount", 0.0) }
        val totalSaved = manualSaved + monthlySavedFromTransactions

        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    showAmountDialog("Savings goal", savingsGoal) {
                        prefs.savingsGoal = it; refreshKey++
                    }
                }
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            val privacyOn by LocalPrivacyMode.current
            FtwText(text = "Savings goal", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart))
            FtwText(
                text = if (savingsGoal > 0.0) formatAmount(savingsGoal) else "Tap to set",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).privacyBlur(privacyOn),
            )
        }

        if (savingsGoal > 0.0) {
            val progress = (totalSaved / savingsGoal).coerceIn(0.0, 1.0).toFloat()
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                val privacyOn by LocalPrivacyMode.current
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = FtwTheme.colors.primary,
                    trackColor = FtwTheme.colors.primaryTrans50,
                )
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    FtwText(
                        text = "${formatAmount(totalSaved)} / ${formatAmount(savingsGoal)}",
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primaryTrans80,
                        modifier = Modifier.privacyBlur(privacyOn),
                    )
                    Spacer(Modifier.weight(1f))
                    FtwText(
                        text = "${(progress * 100).toInt()}%",
                        style = FtwTheme.typography.textSmallBold,
                        color = FtwTheme.colors.primaryTrans80,
                        modifier = Modifier.privacyBlur(privacyOn),
                    )
                }
            }

            // Add savings
            FtwText(
                text = "+ Add savings",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable {
                        showAmountDialog("Add savings", 0.0) { amount ->
                            if (amount <= 0.0) return@showAmountDialog
                            val entry = JSONObject()
                                .put("amount", amount)
                                .put("date", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
                            val arr = runCatching { JSONArray(prefs.savingsEntriesJson) }.getOrDefault(JSONArray())
                            arr.put(entry)
                            prefs.savingsEntriesJson = arr.toString()
                            refreshKey++
                        }
                    }
                    .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
            )
        }

        SectionDivider()

        // Reminder toggle
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { toggleBudgetReminder() }
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.budget_investment_reminder), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart))
            FtwText(
                text = context.getString(if (prefs.budgetReminderEnabled) R.string.on else R.string.off),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        // Reminder day
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showReminderDayDialog() }
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            FtwText(text = context.getString(R.string.budget_reminder_day), style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart))
            FtwText(
                text = prefs.budgetReminderDay.toString(),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        SectionDivider()

        // Ask AI
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                    if (rootUri == null) { context.showToast("Set root first"); return@clickable }
                    val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, android.net.Uri.parse(rootUri))
                    val file = root?.findFile("finance")?.findFile("budget.json")
                    if (file == null) { context.showToast("budget.json not found"); return@clickable }
                    val apps = com.vkpdeveloper.ftw.ai.AiAppDetector.installedAiApps
                    if (apps.isEmpty()) { context.showToast("No AI apps found"); return@clickable }
                    if (apps.size == 1) {
                        launchAiAppFromSettings(context, apps.first(), file.uri)
                    } else {
                        pendingAiUri = file.uri
                        showAiPicker = true
                    }
                }
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            FtwText(text = "Ask AI", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart))
            FtwText(text = "Budget plan", style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd))
        }
    }

    if (showAiPicker && pendingAiUri != null) {
        AiPickerDialog(
            onPick = { app ->
                showAiPicker = false
                launchAiAppFromSettings(context, app, pendingAiUri!!)
                pendingAiUri = null
            },
            onDismiss = { showAiPicker = false; pendingAiUri = null },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FixedPaymentRow(
    payment: FixedPayment,
    income: Double,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val privacyOn by LocalPrivacyMode.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = payment.label.ifBlank { "—" },
            style = FtwTheme.typography.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        FtwText(
            text = if (income > 0.0) formatPercent(payment.amount / income) else "",
            style = FtwTheme.typography.textSmallBold,
            color = FtwTheme.colors.primaryTrans80,
            modifier = Modifier.privacyBlur(privacyOn),
        )
        Spacer(Modifier.weight(1f))
        FtwText(
            text = formatAmount(payment.amount),
            style = FtwTheme.typography.textSmallBold,
            modifier = Modifier.privacyBlur(privacyOn),
        )
    }
}

private fun parseSavingsEntries(json: String): List<JSONObject> {
    val arr = runCatching { JSONArray(json) }.getOrDefault(JSONArray())
    return (0 until arr.length()).map { arr.getJSONObject(it) }
}
