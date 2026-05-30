package com.vkpdeveloper.ftw.ui.compose.screens.settings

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
fun PersonalizationScreen(
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    var appearanceExpanded by remember { mutableStateOf(false) }
    var homeExpanded by remember { mutableStateOf(false) }
    var glanceExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        FtwText(text = "Personalization", style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(20.dp))

        AppearanceSection(
            expanded = appearanceExpanded,
            onToggle = { appearanceExpanded = !appearanceExpanded },
            prefs = prefs,
            viewModel = viewModel,
        )

        Spacer(Modifier.height(12.dp))

        HomeSection(
            expanded = homeExpanded,
            onToggle = { homeExpanded = !homeExpanded },
            prefs = prefs,
            viewModel = viewModel,
        )

        Spacer(Modifier.height(12.dp))

        GlanceSection(
            expanded = glanceExpanded,
            onToggle = { glanceExpanded = !glanceExpanded },
            prefs = prefs,
        )

        Spacer(Modifier.height(64.dp))
    }
}
