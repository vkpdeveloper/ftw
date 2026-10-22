package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.appUsagePermissionGranted
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun HomeSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    val context = LocalContext.current
    var showAppsNumSelector by remember { mutableStateOf(false) }
    var showDateTimeSelector by remember { mutableStateOf(false) }
    var showAlignmentSelector by remember { mutableStateOf(false) }
    var showHomeContentSelector by remember { mutableStateOf(false) }
    var showScreenTimeSelector by remember { mutableStateOf(false) }
    var homeAppsNum by remember { mutableStateOf(prefs.homeAppsNum) }
    var homeContentText by remember {
        mutableStateOf(context.getString(homeContentLabel(prefs.homeContent)))
    }
    var dateTimeText by remember {
        mutableStateOf(
            context.getString(
                when (prefs.dateTimeVisibility) {
                    Constants.DateTime.DATE_ONLY -> R.string.date_only
                    Constants.DateTime.ON -> R.string.on
                    else -> R.string.off
                }
            )
        )
    }
    var alignmentText by remember {
        mutableStateOf(
            when (prefs.homeAlignment) {
                Gravity.START -> context.getString(R.string.left)
                Gravity.END -> context.getString(R.string.right)
                else -> context.getString(R.string.center)
            }
        )
    }
    var bottomText by remember {
        mutableStateOf(
            context.getString(if (prefs.homeBottomAlignment) R.string.bottom_on else R.string.bottom_off)
        )
    }
    var screenTimeEnabled by remember { mutableStateOf(prefs.screenTimeEnabled) }
    var dockText by remember {
        mutableStateOf(context.getString(if (prefs.dockModeEnabled) R.string.on else R.string.off))
    }

    AccordionSection(
        title = context.getString(R.string.home_screen),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        // Apps on home screen
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showAppsNumSelector = !showAppsNumSelector; showDateTimeSelector = false; showAlignmentSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.apps_on_home_screen),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = homeAppsNum.toString(),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showAppsNumSelector) {
            NumberSelector(range = 0..8, onSelect = { num ->
                homeAppsNum = num
                prefs.homeAppsNum = num
                viewModel.refreshHome(true)
                showAppsNumSelector = false
            })
        }

        // Show on home: apps / habits / off
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showHomeContentSelector = !showHomeContentSelector; showAppsNumSelector = false; showDateTimeSelector = false; showAlignmentSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.show_on_home),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = homeContentText,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showHomeContentSelector) {
            OptionSelector(
                options = listOf(
                    context.getString(R.string.home_apps),
                    context.getString(R.string.home_habits),
                    context.getString(R.string.home_tasks),
                    context.getString(R.string.off),
                ),
                selectedIndex = when (prefs.homeContent) {
                    Constants.HomeContent.APPS -> 0
                    Constants.HomeContent.HABITS -> 1
                    Constants.HomeContent.TASKS -> 2
                    else -> 3
                },
                onSelect = { idx ->
                    val selected = when (idx) {
                        0 -> Constants.HomeContent.APPS
                        1 -> Constants.HomeContent.HABITS
                        2 -> Constants.HomeContent.TASKS
                        else -> Constants.HomeContent.OFF
                    }
                    prefs.homeContent = selected
                    homeContentText = context.getString(homeContentLabel(selected))
                    viewModel.refreshHome(true)
                    showHomeContentSelector = false
                },
            )
        }

        // Show date time
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showDateTimeSelector = !showDateTimeSelector; showAppsNumSelector = false; showAlignmentSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.show_date_time),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = dateTimeText,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showDateTimeSelector) {
            OptionSelector(
                options = listOf(
                    context.getString(R.string.on),
                    context.getString(R.string.off),
                    context.getString(R.string.date_only),
                ),
                selectedIndex = when (prefs.dateTimeVisibility) {
                    Constants.DateTime.ON -> 0
                    Constants.DateTime.OFF -> 1
                    else -> 2
                },
                onSelect = { idx ->
                    val selected = when (idx) {
                        0 -> Constants.DateTime.ON
                        1 -> Constants.DateTime.OFF
                        else -> Constants.DateTime.DATE_ONLY
                    }
                    prefs.dateTimeVisibility = selected
                    viewModel.toggleDateTime()
                    dateTimeText = context.getString(
                        when (selected) {
                            Constants.DateTime.DATE_ONLY -> R.string.date_only
                            Constants.DateTime.ON -> R.string.on
                            else -> R.string.off
                        }
                    )
                    showDateTimeSelector = false
                },
            )
        }

        // Alignment
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showAlignmentSelector = !showAlignmentSelector; showAppsNumSelector = false; showDateTimeSelector = false }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.home_layout_alignment),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = alignmentText,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showAlignmentSelector) {
            OptionSelector(
                options = listOf(
                    bottomText,
                    context.getString(R.string.left),
                    context.getString(R.string.center),
                    context.getString(R.string.right),
                ),
                selectedIndex = when (prefs.homeAlignment) {
                    Gravity.START -> 1
                    Gravity.END -> 3
                    else -> 2
                },
                onSelect = { idx ->
                    when (idx) {
                        0 -> {
                            prefs.homeBottomAlignment = !prefs.homeBottomAlignment
                            bottomText = context.getString(
                                if (prefs.homeBottomAlignment) R.string.bottom_on else R.string.bottom_off
                            )
                            viewModel.updateHomeAlignment(prefs.homeAlignment)
                        }
                        1 -> { viewModel.updateHomeAlignment(Gravity.START); alignmentText = context.getString(R.string.left) }
                        2 -> { viewModel.updateHomeAlignment(Gravity.CENTER); alignmentText = context.getString(R.string.center) }
                        3 -> { viewModel.updateHomeAlignment(Gravity.END); alignmentText = context.getString(R.string.right) }
                    }
                    if (idx != 0) showAlignmentSelector = false
                },
            )
        }

        // Screen time
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Box(
                modifier = Modifier.fillMaxWidth()
                    .clickable { showScreenTimeSelector = !showScreenTimeSelector }
                    .padding(top = 12.dp, bottom = 8.dp)
            ) {
                FtwText(
                    text = context.getString(R.string.screen_time),
                    style = FtwTheme.typography.textSmall,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                )
                FtwText(
                    text = context.getString(if (screenTimeEnabled) R.string.on else R.string.off),
                    style = FtwTheme.typography.textSmallBold,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                )
            }
            if (showScreenTimeSelector) {
                OptionSelector(
                    options = listOf(context.getString(R.string.on), context.getString(R.string.off)),
                    selectedIndex = if (screenTimeEnabled) 0 else 1,
                    onSelect = { idx ->
                        screenTimeEnabled = idx == 0
                        prefs.screenTimeEnabled = screenTimeEnabled
                        viewModel.refreshHome(true)
                        showScreenTimeSelector = false
                        if (screenTimeEnabled && !context.appUsagePermissionGranted()) {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        }
                    },
                )
            }
        }

        // Dock mode — big centered clock while charging + physically landscape.
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
                    prefs.dockModeEnabled = !prefs.dockModeEnabled
                    dockText = context.getString(if (prefs.dockModeEnabled) R.string.on else R.string.off)
                    viewModel.refreshHome(true)
                }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.dock_mode),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = dockText,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
    }
}

private fun homeContentLabel(mode: Int): Int = when (mode) {
    Constants.HomeContent.HABITS -> R.string.home_habits
    Constants.HomeContent.TASKS -> R.string.home_tasks
    Constants.HomeContent.OFF -> R.string.off
    else -> R.string.home_apps
}
