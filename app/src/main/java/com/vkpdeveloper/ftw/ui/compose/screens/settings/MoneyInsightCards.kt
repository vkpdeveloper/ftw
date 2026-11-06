package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.SubscriptionReminderScheduler
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.finance.insights.BillSms
import com.vkpdeveloper.ftw.finance.insights.FoundSubscription
import com.vkpdeveloper.ftw.finance.insights.MoneyInsights
import com.vkpdeveloper.ftw.finance.insights.SubscriptionFinder
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText

/** Finance overview, with AI on: the month's pace when it's off (N85) and what's due this week (N48). */
@Composable
fun MoneyInsightCards(onOpen: (SettingsPane) -> Unit) {
    val context = LocalContext.current
    if (!AiGate.isOn(context)) return
    val pace by produceState<String?>(null) { value = MoneyInsights.monthPace(context)?.let(MoneyInsights::paceLine) }
    val bills by produceState(emptyList<com.vkpdeveloper.ftw.finance.insights.Bill>()) {
        value = MoneyInsights.billsDue(context, withinDays = 7)
    }
    pace?.let { SettingsNote(it) }
    if (bills.isNotEmpty()) {
        val now = System.currentTimeMillis()
        SettingsCard(label = "Coming up") {
            bills.forEach { bill ->
                ValueRow(
                    bill.name,
                    bill.amount?.let(::formatAmount) ?: "",
                    subtitle = (if (bill.fromSubscription) "Renews " else "Due ") + BillSms.dueLabel(bill.dueAt, now),
                    amount = true,
                    onClick = if (bill.fromSubscription) ({ onOpen(SettingsPane.SUBSCRIPTIONS) }) else null,
                )
            }
        }
    }
}

/**
 * N83: recurring debits that look like subscriptions FTW doesn't track yet,
 * with when the app was last opened. Add tracks it; Not a subscription
 * hides that merchant for good (a setting, so it is in config.json).
 */
@Composable
fun FoundSubscriptionsCard(prefs: Prefs, onAdded: () -> Unit) {
    val context = LocalContext.current
    if (!AiGate.isOn(context)) return
    var version by remember { mutableIntStateOf(0) }
    val found by produceState(emptyList<FoundSubscription>(), version) { value = MoneyInsights.foundSubscriptions(context) }
    var open by remember { mutableStateOf<FoundSubscription?>(null) }
    if (found.isEmpty()) return
    SettingsCard(label = "Found") {
        found.forEach { sub ->
            val days = sub.packageName?.let { MoneyInsights.daysSinceOpened(context, it) }
            val opened = when {
                days == null -> null
                days >= 90 -> "not opened in 90 days"
                days == 0 -> "opened today"
                else -> "last opened $days ${if (days == 1) "day" else "days"} ago"
            }
            ValueRow(
                sub.name,
                formatAmount(sub.amount),
                subtitle = listOfNotNull("Monthly", opened).joinToString(", "),
                amount = true,
                onClick = { open = sub },
            )
        }
    }
    open?.let { sub ->
        FtwSheet(onDismiss = { open = null }, title = sub.name) {
            SheetText("${formatAmount(sub.amount)} about every month.")
            SheetAction("Add", onClick = {
                SubscriptionStore.addSubscription(context, sub.name, sub.amount, SubscriptionFinder.debitDay(sub.lastDebit))
                SubscriptionReminderScheduler.schedule(context)
                open = null
                version++
                onAdded()
            })
            SheetAction("Not a subscription", onClick = {
                val life = prefs.lifeConfig
                prefs.lifeConfig = life.copy(notSubscriptions = (life.notSubscriptions + sub.key).distinct())
                open = null
                version++
            })
        }
    }
}
