package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.appcompat.app.AlertDialog
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.finance.SubscriptionReminderScheduler
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SubscriptionsSection(
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    var refreshKey by remember { mutableStateOf(0) }
    val subs = remember(refreshKey) { SubscriptionStore.read(context) }
    val activeSubs = subs.filter { !it.deleted }
    val totalMonthly = activeSubs.sumOf { it.amount }

    fun showAddDialog() {
        val dp = context.resources.displayMetrics.density
        val nameInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            hint = "Name (e.g. Netflix)"
        }
        val amountInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "Amount"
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
                SubscriptionReminderScheduler.schedule(context)
                refreshKey++
            }
            .setNegativeButton(R.string.budget_cancel, null)
            .show()
    }

    AccordionSection(
        title = "Your Subscriptions",
        expanded = expanded,
        onToggle = onToggle,
    ) {
        if (activeSubs.isEmpty()) {
            FtwText(
                text = "No subscriptions yet",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            )
        } else {
            activeSubs.forEach { sub ->
                val privacyOn by LocalPrivacyMode.current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {},
                            onLongClick = {
                                AlertDialog.Builder(context)
                                    .setTitle("Delete ${sub.name}?")
                                    .setMessage("This won't erase history. Add it again later to restore.")
                                    .setPositiveButton("Delete") { _, _ ->
                                        SubscriptionStore.deleteSubscription(context, sub.id)
                                        refreshKey++
                                    }
                                    .setNegativeButton(R.string.budget_cancel, null)
                                    .show()
                            },
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        FtwText(
                            text = sub.name,
                            style = FtwTheme.typography.textSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FtwText(
                            text = nextDueDate(sub.debitDay),
                            style = FtwTheme.typography.textSmall,
                            color = FtwTheme.colors.primaryTrans50,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    FtwText(
                        text = formatAmount(sub.amount),
                        style = FtwTheme.typography.textSmallBold,
                        modifier = Modifier.privacyBlur(privacyOn),
                    )
                }
            }

            SectionDivider()

            // Total
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 8.dp)
            ) {
                val privacyOn by LocalPrivacyMode.current
                FtwText(text = "Monthly total", style = FtwTheme.typography.textSmall, modifier = Modifier.align(Alignment.CenterStart))
                FtwText(text = formatAmount(totalMonthly), style = FtwTheme.typography.textSmallBold, modifier = Modifier.align(Alignment.CenterEnd).privacyBlur(privacyOn))
            }
        }

        SectionDivider()

        FtwText(
            text = "+ Add subscription",
            style = FtwTheme.typography.textSmallBold,
            modifier = Modifier
                .clickable { showAddDialog() }
                .padding(start = 8.dp, top = 4.dp, bottom = 8.dp, end = 8.dp),
        )
    }
}

internal fun nextDueDate(debitDay: Int): String {
    val cal = Calendar.getInstance()
    val today = cal.get(Calendar.DAY_OF_MONTH)
    if (debitDay <= today) cal.add(Calendar.MONTH, 1)
    cal.set(Calendar.DAY_OF_MONTH, debitDay.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
    return "Due ${SimpleDateFormat("d MMM", Locale.getDefault()).format(cal.time)}"
}