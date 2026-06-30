package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.AppCurrency
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField

/**
 * Picks the launcher-wide display currency. Switching only changes the symbol
 * shown everywhere — stored transaction amounts are untouched, so no data is
 * lost. Defaults are detected from the device locale on first run.
 */
@Composable
fun CurrencySection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
) {
    val context = LocalContext.current
    val current = CurrencyController.selected
    var search by remember { mutableStateOf("") }

    val filtered = remember(search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) AppCurrency.ALL
        else AppCurrency.ALL.filter {
            it.code.lowercase().contains(q) || it.displayName.lowercase().contains(q)
        }
    }

    AccordionSection(
        title = "Currency",
        expanded = expanded,
        onToggle = onToggle,
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp)) {
            FtwText(
                text = "Display currency",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = "${current.symbol}  ${current.code}",
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        FtwText(
            text = "Only the symbol changes — your spends, budget and subscriptions keep every saved amount.",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
        )

        SimpleTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = "Search currency",
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        Spacer(Modifier.height(6.dp))

        Column(
            modifier = Modifier.fillMaxWidth()
                .heightIn(max = 280.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(FtwTheme.colors.primaryShadeDark)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
        ) {
            filtered.forEach { currency ->
                val selected = current.code == currency.code
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            CurrencyController.select(prefs, currency)
                            search = ""
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    FtwText(
                        text = "${currency.symbol}   ${currency.displayName}",
                        style = if (selected) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    FtwText(
                        text = if (selected) "✓" else currency.code,
                        style = if (selected) FtwTheme.typography.textSmallBold else FtwTheme.typography.textSmall,
                        color = if (selected) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }
}
