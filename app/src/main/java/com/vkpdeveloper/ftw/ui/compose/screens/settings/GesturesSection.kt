package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ai.AiAppDetector
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun GesturesScreen(
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    var gesturesExpanded by remember { mutableStateOf(true) }
    var aiExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 35.dp, bottom = 28.dp)
    ) {
        HiddenSubScreenTitleSpace("Gestures")

        GesturesSection(
            expanded = gesturesExpanded,
            onToggle = { gesturesExpanded = !gesturesExpanded },
            prefs = prefs,
            viewModel = viewModel,
        )

        if (AiAppDetector.hasAny()) {
            Spacer(Modifier.height(12.dp))
            AiSection(
                expanded = aiExpanded,
                onToggle = { aiExpanded = !aiExpanded },
                prefs = prefs,
            )
        }

        Spacer(Modifier.height(64.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GesturesSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
) {
    val context = LocalContext.current
    var showSwipeDownSelector by remember { mutableStateOf(false) }
    var swipeDownText by remember {
        mutableStateOf(
            context.getString(
                when (prefs.swipeDownAction) {
                    Constants.SwipeDownAction.NOTIFICATIONS -> R.string.notifications
                    else -> R.string.search
                }
            )
        )
    }
    var accessibilityEnabled by remember { mutableStateOf(isAccessServiceEnabled(context)) }
    var showAccessibilityOverlay by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = isAccessServiceEnabled(context)
    }

    val lockText = context.getString(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (accessibilityEnabled) R.string.on else R.string.off
        } else {
            if (prefs.lockModeOn) R.string.on else R.string.off
        }
    )

    AccordionSection(
        title = context.getString(R.string.gestures),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        // Swipe down action
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { showSwipeDownSelector = !showSwipeDownSelector }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.swipe_down_for),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = swipeDownText,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (showSwipeDownSelector) {
            OptionSelector(
                options = listOf(
                    context.getString(R.string.notifications),
                    context.getString(R.string.search),
                ),
                selectedIndex = if (prefs.swipeDownAction == Constants.SwipeDownAction.NOTIFICATIONS) 0 else 1,
                onSelect = { idx ->
                    val action = if (idx == 0) Constants.SwipeDownAction.NOTIFICATIONS else Constants.SwipeDownAction.SEARCH
                    prefs.swipeDownAction = action
                    swipeDownText = context.getString(
                        if (action == Constants.SwipeDownAction.NOTIFICATIONS) R.string.notifications else R.string.search
                    )
                    showSwipeDownSelector = false
                },
            )
        }

        // Double tap to lock
        Box(
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            if (accessibilityEnabled) {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            } else {
                                showAccessibilityOverlay = true
                            }
                        } else {
                            // Pre-P: toggle admin
                            prefs.lockModeOn = !prefs.lockModeOn
                        }
                    },
                    onLongClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
                .padding(top = 12.dp, bottom = 8.dp, start = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.double_tap_to_lock_screen),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            FtwText(
                text = lockText,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp),
            )
        }
    }

    // Accessibility overlay (shown when lock toggle is tapped on P+)
    if (showAccessibilityOverlay) {
        AccessibilityOverlay(
            onClose = { showAccessibilityOverlay = false },
            onEnable = {
                showAccessibilityOverlay = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
        )
    }
}

@Composable
fun AccessibilityOverlay(
    onClose: () -> Unit,
    onEnable: () -> Unit,
) {
    val context = LocalContext.current
    var showTroubleshooting by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxWidth().padding(8.dp)
        ) {
            FtwText(
                text = context.getString(
                    if (showTroubleshooting) R.string.double_tap_lock_help_title
                    else R.string.double_tap_lock
                ),
                style = FtwTheme.typography.textLarge,
            )
            FtwText(
                text = context.getString(
                    if (showTroubleshooting) R.string.double_tap_lock_help
                    else R.string.accessibility_disclosure
                ),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.padding(top = 16.dp),
            )
            androidx.compose.foundation.layout.Row(
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    FtwText(
                        text = context.getString(
                            if (showTroubleshooting) R.string.back
                            else R.string.troubleshoot
                        ),
                        style = FtwTheme.typography.textSmall,
                        modifier = Modifier
                            .clickable { showTroubleshooting = !showTroubleshooting }
                            .padding(vertical = 4.dp),
                    )
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                if (!showTroubleshooting) {
                    FtwText(
                        text = context.getString(R.string.close),
                        style = FtwTheme.typography.textSmallBold,
                        modifier = Modifier
                            .clickable { onClose() }
                            .padding(vertical = 4.dp, horizontal = 20.dp),
                    )
                }
                FtwText(
                    text = context.getString(
                        if (showTroubleshooting) R.string.open_accessibility_settings
                        else R.string.enable
                    ),
                    style = FtwTheme.typography.textSmallBold,
                    modifier = Modifier
                        .clickable { onEnable() }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}
