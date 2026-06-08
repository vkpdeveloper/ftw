package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Context
import android.content.Intent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Prefs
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

private const val SPENTS_BREAKDOWN_LIMIT = 8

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
    var todayValue by remember { mutableStateOf(0.0) }
    var weekValue by remember { mutableStateOf(0.0) }
    var selectedWeekStart by remember { mutableStateOf(SpentsCalendar.thisWeekStart()) }
    var weekRange by remember { mutableStateOf(SpentsCalendar.formatRange(selectedWeekStart)) }
    var merchantRows by remember { mutableStateOf<List<MerchantSum>>(emptyList()) }
    var categoryRows by remember { mutableStateOf<List<CategorySum>>(emptyList()) }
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

    // Observe today
    LaunchedEffect(Unit) {
        spentsDao.observeDailySpend(SpentsCalendar.today()).collect { todayValue = it }
    }

    // Observe week
    LaunchedEffect(selectedWeekStart) {
        weekRange = SpentsCalendar.formatRange(selectedWeekStart)
        launch { spentsDao.observeWeeklySpend(selectedWeekStart).collect { weekValue = it } }
        launch { spentsDao.observeWeeklyByMerchant(selectedWeekStart).collect { merchantRows = it } }
        launch { spentsDao.observeWeeklyByCategory(selectedWeekStart).collect { categoryRows = it } }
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

        // Today
        SettingsRow(label = "Today", value = formatAmount(todayValue), valueIsAmount = true)

        // This week
        SettingsRow(label = "This week", value = formatAmount(weekValue), valueIsAmount = true)

        // Week navigation
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "←",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable { selectedWeekStart = SpentsCalendar.shiftWeek(selectedWeekStart, -1) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            FtwText(
                text = weekRange,
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            FtwText(
                text = "→",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable { selectedWeekStart = SpentsCalendar.shiftWeek(selectedWeekStart, 1) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        // By merchant
        FtwText(
            text = "By merchant",
            style = FtwTheme.typography.textSmall,
            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp),
        )
        if (merchantRows.isEmpty()) {
            FtwText(
                text = "—",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
            )
        } else {
            merchantRows.take(SPENTS_BREAKDOWN_LIMIT).forEach { row ->
                BreakdownRow(label = row.merchant.ifBlank { "—" }, amount = row.total)
            }
        }

        // By category
        FtwText(
            text = "By category",
            style = FtwTheme.typography.textSmall,
            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp),
        )
        if (categoryRows.isEmpty()) {
            FtwText(
                text = "—",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
            )
        } else {
            categoryRows.take(SPENTS_BREAKDOWN_LIMIT).forEach { row ->
                BreakdownRow(label = row.category.ifBlank { "—" }, amount = row.total)
            }
        }

        SectionDivider()

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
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
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(
                text = "Generate last month report",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = "Run",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        // Ask AI — sends current week's spend file
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val rootUri = prefs.moneyLogDirectoryUri.takeIf { it.isNotBlank() }
                    if (rootUri == null) { context.showToast("Set root first"); return@clickable }
                    val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, android.net.Uri.parse(rootUri))
                    val financeDir = root?.findFile("finance")
                    val weekEnd = SpentsCalendar.weekEndOf(selectedWeekStart)
                    val fileName = "${selectedWeekStart}_${weekEnd}.json"
                    val file = financeDir?.findFile(fileName)
                    if (file == null) { context.showToast("$fileName not found"); return@clickable }
                    val apps = com.vkpdeveloper.ftw.ai.AiAppDetector.installedAiApps
                    if (apps.isEmpty()) { context.showToast("No AI apps found"); return@clickable }
                    if (apps.size == 1) {
                        launchAiAppFromSettings(context, apps.first(), file.uri)
                    } else {
                        pendingAiUri = file.uri
                        showAiPicker = true
                    }
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(
                text = "Ask AI",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = weekRange,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        // Rebuild database
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    if (prefs.moneyLogDirectoryUri.isBlank()) {
                        context.showToast("Set root first")
                    } else {
                        viewModel.rebuildSpentsDatabase()
                        context.showToast("Rebuilding…")
                    }
                }
                .padding(vertical = 8.dp)
        ) {
            FtwText(
                text = "Rebuild database",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = "Run",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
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
    if (value == 0.0) return "0"
    val rounded = value.roundToLong()
    return NumberFormat.getNumberInstance(Locale.getDefault()).format(rounded)
}

fun formatPercent(fraction: Double): String {
    val pct = (fraction * 100.0).roundToLong()
    return "$pct%"
}
