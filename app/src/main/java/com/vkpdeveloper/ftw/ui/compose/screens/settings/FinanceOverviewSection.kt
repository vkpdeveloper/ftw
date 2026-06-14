package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.BudgetData
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.spents.SpentsCalendar
import com.vkpdeveloper.ftw.finance.spents.SpentsDatabase
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlin.math.max

/**
 * Always-on monthly snapshot at the top of the Finance screen.
 *
 * Frames the month as income → where it went: how much was made, invested and
 * spent, and what's left. Plan figures (income, investment target, spendable)
 * come from the budget; the actuals come from the Spents cache, month-to-date.
 *
 * Actuals can exceed plan (earned more, invested more, overspent). We never
 * mutate the budget — instead the income base is `max(plannedIncome, made)` so
 * the shares stay sane both early in the month (salary not yet credited) and
 * when the user out-earns the plan.
 */
@Composable
fun FinanceOverview(
    prefs: Prefs,
    onOpenBudget: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val spentsDao = remember { SpentsDatabase.getInstance(context).spentsDao() }

    val monthStart = SpentsCalendar.thisMonthStart()
    val monthEnd = SpentsCalendar.thisMonthEnd()
    val monthLabel = SpentsCalendar.currentRange(SpentsCalendar.Period.MONTH).label

    var made by remember { mutableStateOf(0.0) }
    var invested by remember { mutableStateOf(0.0) }
    var spent by remember { mutableStateOf(0.0) }

    LaunchedEffect(monthStart) {
        spentsDao.observeMonthlyIncome(monthStart, monthEnd).collect { made = it }
    }
    LaunchedEffect(monthStart) {
        spentsDao.observeMonthlyInvestment(monthStart, monthEnd).collect { invested = it }
    }
    LaunchedEffect(monthStart) {
        spentsDao.observeRangeSpend(monthStart, monthEnd).collect { spent = it }
    }

    // Plan figures (never mutated here).
    val plannedIncome = prefs.budgetIncome
    val investTarget = prefs.budgetInvestment
    val rent = prefs.budgetRent
    val fixedTotal = BudgetData.totalFixedPayments(
        BudgetData.fixedPaymentsFromJson(prefs.budgetFixedPaymentsJson)
    )
    val subsTotal = SubscriptionStore.read(context).filter { !it.deleted }.sumOf { it.amount }
    val spendable = plannedIncome - investTarget - rent - fixedTotal - subsTotal

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShade)
            .padding(12.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 4.dp)) {
            FtwText(text = monthLabel, style = FtwTheme.typography.textLarge)
        }

        if (plannedIncome <= 0.0) {
            // Not configured yet — nudge into the budget instead of an empty card.
            FtwText(
                text = "Set up your budget to see this month's snapshot.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier
                    .clickable { onOpenBudget() }
                    .padding(start = 8.dp, top = 4.dp, bottom = 8.dp, end = 8.dp),
            )
            return@Column
        }

        // Income base absorbs over-earning while staying stable early in the
        // month before income lands.
        val incomeBase = max(plannedIncome, made)
        val remaining = incomeBase - invested - spent

        OverviewRow(
            label = "Made",
            amount = if (made > 0.0) made else plannedIncome,
            share = null,
            note = when {
                made <= 0.0 -> "planned"
                made > plannedIncome -> "+${formatAmount(made - plannedIncome)} vs plan"
                made < plannedIncome -> "${formatAmount(plannedIncome - made)} below plan"
                else -> null
            },
        )
        OverviewRow(
            label = "Invested",
            amount = invested,
            share = if (incomeBase > 0.0) invested / incomeBase else null,
            note = when {
                investTarget <= 0.0 -> null
                invested > investTarget -> "+${formatAmount(invested - investTarget)} vs target"
                else -> "${formatAmount(investTarget - invested)} to target"
            },
        )
        OverviewRow(
            label = "Spent",
            amount = spent,
            share = if (incomeBase > 0.0) spent / incomeBase else null,
            // Spendable is the guilt-free pool; note tracks against it, while the
            // bar and over-check below run against raw income.
            note = when {
                spendable <= 0.0 -> null
                spent <= spendable -> "${formatAmount(spendable - spent)} guilt-free left"
                else -> "${formatAmount(spent - spendable)} past guilt-free"
            },
        )

        // Pace bar: invested + spent stacked against raw income — both are
        // claims on the same income, so they share one bar. The unfilled tail
        // is what's Remaining.
        if (incomeBase > 0.0) {
            Spacer(Modifier.height(6.dp))
            IncomeUsageBar(
                investedFraction = (invested / incomeBase).toFloat(),
                spentFraction = (spent / incomeBase).toFloat(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            )
        }

        SectionDivider()

        // The bottom line — what's left after everything came out. Negative
        // means investments + spending dipped past income this month.
        OverviewRow(
            label = "Remaining",
            amount = remaining,
            share = if (incomeBase > 0.0) remaining / incomeBase else null,
            note = if (remaining < 0.0) "past income" else null,
            bold = true,
        )
    }
}

/**
 * One income bar with two stacked segments: invested (dim) then spent (bright),
 * split by a small gap, on a dark track. The unfilled tail is what's Remaining.
 * A legend underneath names the shades since the palette is monochrome.
 * Segments are clamped so they never overflow even when the month runs past
 * income.
 */
@Composable
private fun IncomeUsageBar(
    investedFraction: Float,
    spentFraction: Float,
    modifier: Modifier = Modifier,
) {
    val invested = investedFraction.coerceIn(0f, 1f)
    val spent = spentFraction.coerceIn(0f, 1f - invested)
    val rest = (1f - invested - spent).coerceAtLeast(0f)
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(FtwTheme.colors.primaryShadeDark),
        ) {
            if (invested > 0f) {
                Box(
                    Modifier.fillMaxHeight().weight(invested)
                        .clip(RoundedCornerShape(4.dp))
                        .background(FtwTheme.colors.primaryTrans50),
                )
            }
            if (invested > 0f && spent > 0f) Spacer(Modifier.width(2.dp))
            if (spent > 0f) {
                Box(
                    Modifier.fillMaxHeight().weight(spent)
                        .clip(RoundedCornerShape(4.dp))
                        .background(FtwTheme.colors.primary),
                )
            }
            if (rest > 0f) Spacer(Modifier.weight(rest))
        }
        Row(
            modifier = Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LegendItem(color = FtwTheme.colors.primaryTrans50, label = "Invested")
            Spacer(Modifier.width(16.dp))
            LegendItem(color = FtwTheme.colors.primary, label = "Spent")
        }
    }
}

@Composable
private fun LegendItem(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .height(8.dp)
                .width(8.dp)
                .clip(RoundedCornerShape(50))
                .background(color),
        )
        Spacer(Modifier.width(6.dp))
        FtwText(
            text = label,
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans80,
        )
    }
}

/**
 * `label  share    …    amount` on one line, with an optional dim delta note on
 * a second line under the label. Keeping the note off the amount line stops big
 * numbers from wrapping.
 */
@Composable
private fun OverviewRow(
    label: String,
    amount: Double,
    share: Double?,
    note: String? = null,
    bold: Boolean = false,
) {
    val privacyOn by LocalPrivacyMode.current
    val labelStyle = if (bold) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FtwText(text = label, style = labelStyle)
            if (share != null) {
                Spacer(Modifier.width(6.dp))
                FtwText(
                    text = formatPercent(share),
                    style = FtwTheme.typography.textSmallBold,
                    color = FtwTheme.colors.primaryTrans80,
                    modifier = Modifier.privacyBlur(privacyOn),
                )
            }
            Spacer(Modifier.weight(1f))
            FtwText(
                text = formatAmount(amount),
                style = FtwTheme.typography.textSmallBold,
                maxLines = 1,
                modifier = Modifier.privacyBlur(privacyOn),
            )
        }
        if (note != null) {
            FtwText(
                text = note,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                maxLines = 1,
                modifier = Modifier.padding(top = 2.dp).privacyBlur(privacyOn),
            )
        }
    }
}
