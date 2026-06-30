package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun LifeOsScreen(
    prefs: Prefs,
    viewModel: MainViewModel,
    notificationPermissionLauncher: ActivityResultLauncher<String>,
    onNavigateToSpendSetup: () -> Unit,
) {
    var spentsExpanded by remember { mutableStateOf(false) }
    var budgetExpanded by remember { mutableStateOf(false) }
    var subscriptionsExpanded by remember { mutableStateOf(false) }
    var currencyExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        HiddenSubScreenTitleSpace("Life OS")

        FinanceOverview(
            prefs = prefs,
            onOpenBudget = { budgetExpanded = true },
        )

        Spacer(Modifier.height(12.dp))

        SpentsSection(
            expanded = spentsExpanded,
            onToggle = { spentsExpanded = !spentsExpanded },
            viewModel = viewModel,
            prefs = prefs,
            onNavigateToSetup = onNavigateToSpendSetup,
        )

        Spacer(Modifier.height(12.dp))

        BudgetSection(
            expanded = budgetExpanded,
            onToggle = { budgetExpanded = !budgetExpanded },
            prefs = prefs,
            notificationPermissionLauncher = notificationPermissionLauncher,
            onOpenSubscriptions = { subscriptionsExpanded = true },
        )

        Spacer(Modifier.height(12.dp))

        SubscriptionsSection(
            expanded = subscriptionsExpanded,
            onToggle = { subscriptionsExpanded = !subscriptionsExpanded },
        )

        Spacer(Modifier.height(12.dp))

        CurrencySection(
            expanded = currencyExpanded,
            onToggle = { currencyExpanded = !currencyExpanded },
            prefs = prefs,
        )

        Spacer(Modifier.height(64.dp))
    }
}
