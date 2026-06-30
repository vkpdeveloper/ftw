package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.MonthlySpendReportGenerator
import com.vkpdeveloper.ftw.finance.MonthlySpendReportReceiver
import com.vkpdeveloper.ftw.finance.spents.CategorySum
import com.vkpdeveloper.ftw.finance.spents.MerchantSum
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.finance.spents.SpentsSyncWorker
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

private const val SPENTS_BREAKDOWN_LIMIT = 5

private val SPENTS_CAPABILITIES = listOf(
    com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability.FINANCE_FOLDER,
    com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability.SMS,
    com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability.OVERLAY,
    com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability.NOTIFICATION_LISTENER,
    com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability.BATTERY_OPTIMIZATION,
)

@Composable
fun SpentsSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    viewModel: MainViewModel,
    prefs: Prefs,
    onNavigateToSetup: () -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val spentsDao = remember { SpentsDatabase.getInstance(context).spentsDao() }
    var period by remember { mutableStateOf(SpentsCalendar.Period.WEEK) }
    var range by remember { mutableStateOf(SpentsCalendar.currentRange(SpentsCalendar.Period.WEEK)) }
    var spend by remember { mutableStateOf(0.0) }
    var prevSpend by remember { mutableStateOf(0.0) }
    var merchantRows by remember { mutableStateOf<List<MerchantSum>>(emptyList()) }
    var categoryRows by remember { mutableStateOf<List<CategorySum>>(emptyList()) }
    var breakdownByMerchant by remember { mutableStateOf(false) }
    var breakdownExpanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var earliestDay by remember { mutableStateOf<String?>(null) }
    var showAiPicker by remember { mutableStateOf(false) }
    var pendingAiUri by remember { mutableStateOf<android.net.Uri?>(null) }

    // Kickoff sync
    LaunchedEffect(Unit) {
        if (prefs.moneyLogDirectoryUri.isNotBlank()) {
            val request = OneTimeWorkRequestBuilder<SpentsSyncWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "SPENTS_SYNC_KICKOFF", ExistingWorkPolicy.KEEP, request
            )
        }
    }

    // Earliest data point on record — bounds how far back the user can page.
    LaunchedEffect(Unit) {
        spentsDao.observeEarliestDay().collect { earliestDay = it }
    }

    // Observe the selected range (and the previous one, for the delta).
    LaunchedEffect(range) {
        val prev = SpentsCalendar.previousRange(period, range)
        launch { spentsDao.observeRangeSpend(range.start, range.end).collect { spend = it } }
        launch { spentsDao.observeRangeSpend(prev.start, prev.end).collect { prevSpend = it } }
        launch { spentsDao.observeRangeByMerchant(range.start, range.end).collect { merchantRows = it } }
        launch { spentsDao.observeRangeByCategory(range.start, range.end).collect { categoryRows = it } }
    }

    AccordionSection(title = "Spents", expanded = expanded, onToggle = onToggle) {
        // Just-in-time setup banner: shown only when one or more of the
        // five capabilities the spending tracker depends on is not yet
        // granted. Routes the user to the Setup hub instead of jumping
        // straight into a system dialog without context.
        val grantedCount = SPENTS_CAPABILITIES.count {
            com.vkpdeveloper.ftw.onboarding.PermissionStatus.isGranted(context, prefs, it)
        }
        if (grantedCount < SPENTS_CAPABILITIES.size) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToSetup() }
                    .padding(top = 12.dp, bottom = 8.dp, start = 8.dp, end = 8.dp),
            ) {
                Column {
                    FtwText(
                        text = "Spending tracker setup",
                        style = FtwTheme.typography.textSmallBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    FtwText(
                        text = "$grantedCount of ${SPENTS_CAPABILITIES.size} ready. Tap to enable the rest.",
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primaryTrans80,
                        alpha = 0.8f,
                    )
                }
            }
        }

        // Period selector — drives every figure below.
        PeriodSelector(
            selected = period,
            onSelect = { picked ->
                if (picked != period) {
                    period = picked
                    range = SpentsCalendar.currentRange(picked)
                    breakdownExpanded = false
                }
            },
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        )

        // Hero: navigable range + total + delta vs the previous period.
        // Don't page into the future, nor before the earliest recorded data.
        val canGoForward = range.start < SpentsCalendar.currentRange(period).start
        val canGoBack = earliestDay?.let { it < range.start } ?: false
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "←",
                style = FtwTheme.typography.textSmallBold,
                color = if (canGoBack) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                alpha = if (canGoBack) 1f else 0.4f,
                modifier = Modifier
                    .then(if (canGoBack) Modifier.clickable { range = SpentsCalendar.shiftRange(period, range, -1) } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            FtwText(
                text = range.label,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            FtwText(
                text = "→",
                style = FtwTheme.typography.textSmallBold,
                color = if (canGoForward) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                alpha = if (canGoForward) 1f else 0.4f,
                modifier = Modifier
                    .then(if (canGoForward) Modifier.clickable { range = SpentsCalendar.shiftRange(period, range, 1) } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        val privacyOn by LocalPrivacyMode.current
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(
                text = formatAmount(spend),
                style = FtwTheme.typography.textLarge.copy(fontSize = 34.sp),
                modifier = Modifier.privacyBlur(privacyOn),
            )
            DeltaLabel(spend = spend, previous = prevSpend, period = period)
        }

        // Breakdown — one toggled list (merchant or category).
        BreakdownToggle(
            byMerchant = breakdownByMerchant,
            onSelect = { breakdownByMerchant = it; breakdownExpanded = false },
            modifier = Modifier.padding(top = 4.dp),
        )
        val breakdownRows: List<Pair<String, Double>> = if (breakdownByMerchant) {
            merchantRows.map { it.merchant.ifBlank { "—" } to it.total }
        } else {
            categoryRows.map { it.category.ifBlank { "—" } to it.total }
        }
        if (breakdownRows.isEmpty()) {
            FtwText(
                text = "—",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp),
            )
        } else {
            val limit = if (breakdownExpanded) breakdownRows.size else SPENTS_BREAKDOWN_LIMIT
            breakdownRows.take(limit).forEach { (label, total) ->
                BreakdownRow(label = label, amount = total)
            }
            val hidden = breakdownRows.size - SPENTS_BREAKDOWN_LIMIT
            if (hidden > 0) {
                FtwText(
                    text = if (breakdownExpanded) "Show less" else "+ $hidden more",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans50,
                    modifier = Modifier
                        .clickable { breakdownExpanded = !breakdownExpanded }
                        .padding(start = 8.dp, top = 6.dp, bottom = 4.dp),
                )
            }
        }

        SectionDivider()

        // Generate last month's report (independent of the selected period).
        SettingsRow(
            label = "Generate last month report",
            value = "Run",
            onClick = {
                if (prefs.moneyLogDirectoryUri.isBlank()) {
                    context.showToast("Set root first")
                } else {
                    coroutineScope.launch {
                        context.showToast("Generating report…")
                        val result = withContext(Dispatchers.IO) {
                            MonthlySpendReportGenerator(context).generatePreviousMonth()
                        }
                        if (result == null) {
                            context.showToast("Report generation failed")
                        } else {
                            MonthlySpendReportReceiver.showReportNotification(context, result)
                            context.showToast("Generated ${result.fileName}")
                        }
                    }
                }
            },
        )

        // Ask AI — sends the selected week's spend file. Only weeks have a
        // canonical JSON on disk, so this is offered in Week mode only.
        if (period == SpentsCalendar.Period.WEEK) {
            SettingsRow(
                label = "Ask AI",
                value = range.label,
                onClick = {
                    val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                    if (rootUri == null) { context.showToast("Set root first"); return@SettingsRow }
                    val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, android.net.Uri.parse(rootUri))
                    val financeDir = root?.findFile("finance")
                    val fileName = "${range.start}_${range.end}.json"
                    val file = financeDir?.findFile(fileName)
                    if (file == null) { context.showToast("$fileName not found"); return@SettingsRow }
                    val apps = com.vkpdeveloper.ftw.ai.AiAppDetector.installedAiApps
                    if (apps.isEmpty()) { context.showToast("No AI apps found"); return@SettingsRow }
                    if (apps.size == 1) {
                        launchAiAppFromSettings(context, apps.first(), file.uri)
                    } else {
                        pendingAiUri = file.uri
                        showAiPicker = true
                    }
                },
            )
        }

        // Advanced — maintenance actions, collapsed by default.
        SettingsRow(
            label = "Advanced",
            value = if (advancedExpanded) "−" else "+",
            onClick = { advancedExpanded = !advancedExpanded },
        )
        if (advancedExpanded) {
            SettingsRow(
                label = "Rebuild database",
                value = "Run",
                onClick = {
                    if (prefs.moneyLogDirectoryUri.isBlank()) {
                        context.showToast("Set root first")
                    } else {
                        viewModel.rebuildSpentsDatabase()
                        context.showToast("Rebuilding…")
                    }
                },
            )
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

/** Day / Week / Month segmented control. Selected item is bold + full opacity. */
@Composable
private fun PeriodSelector(
    selected: SpentsCalendar.Period,
    onSelect: (SpentsCalendar.Period) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        SpentsCalendar.Period.DAY to "Day",
        SpentsCalendar.Period.WEEK to "Week",
        SpentsCalendar.Period.MONTH to "Month",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(horizontal = 4.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            FtwText(
                text = label,
                style = if (active) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
                color = if (active) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                modifier = Modifier
                    .clickable { onSelect(value) }
                    .padding(vertical = 8.dp, horizontal = 12.dp),
            )
        }
    }
}

/** Merchant / Category toggle for the breakdown list. */
@Composable
private fun BreakdownToggle(
    byMerchant: Boolean,
    onSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FtwText(
            text = "Category",
            style = if (!byMerchant) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
            color = if (!byMerchant) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
            modifier = Modifier
                .clickable { onSelect(false) }
                .padding(start = 8.dp, top = 8.dp, bottom = 4.dp, end = 16.dp),
        )
        FtwText(
            text = "Merchant",
            style = if (byMerchant) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
            color = if (byMerchant) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
            modifier = Modifier
                .clickable { onSelect(true) }
                .padding(top = 8.dp, bottom = 4.dp, end = 16.dp),
        )
    }
}

/** "↓ 12% vs last week" — dim, glyph-only (palette is monochrome). */
@Composable
private fun DeltaLabel(spend: Double, previous: Double, period: SpentsCalendar.Period) {
    if (previous <= 0.0) return
    val fraction = (spend - previous) / previous
    val pct = kotlin.math.abs(fraction * 100.0).roundToLong()
    if (pct == 0L) return
    val arrow = if (fraction > 0) "↑" else "↓"
    FtwText(
        text = "$arrow $pct% vs ${SpentsCalendar.previousLabel(period)}",
        style = FtwTheme.typography.textSmall,
        color = FtwTheme.colors.primaryTrans50,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
fun BreakdownRow(label: String, amount: Double) {
    val privacyOn by LocalPrivacyMode.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = label,
            style = FtwTheme.typography.textSmall,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(12.dp))
        FtwText(
            text = formatAmount(amount),
            style = FtwTheme.typography.textSmallBold,
            modifier = Modifier.privacyBlur(privacyOn),
        )
    }
}

fun formatAmount(value: Double): String {
    val rounded = value.roundToLong()
    val grouped = NumberFormat.getNumberInstance(Locale.getDefault()).format(rounded)
    return "${CurrencyController.symbol}$grouped"
}

fun formatPercent(fraction: Double): String {
    val pct = (fraction * 100.0).roundToLong()
    return "$pct%"
}
