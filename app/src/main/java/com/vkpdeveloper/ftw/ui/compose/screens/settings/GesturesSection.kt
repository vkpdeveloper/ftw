package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import com.vkpdeveloper.ftw.helper.isAccessServiceEnabled
import com.vkpdeveloper.ftw.helper.openUrl
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GesturesSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
    viewModel: MainViewModel,
    onNavigateToAppList: (flag: Int) -> Unit,
) {
    val context = LocalContext.current
    var swipeLeftText by remember { mutableStateOf(prefs.appNameSwipeLeft) }
    var swipeRightText by remember { mutableStateOf(prefs.appNameSwipeRight) }
    var swipeLeftEnabled by remember { mutableStateOf(prefs.swipeLeftEnabled) }
    var swipeRightEnabled by remember { mutableStateOf(prefs.swipeRightEnabled) }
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
    var lockText by remember {
        mutableStateOf(
            context.getString(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    if (isAccessServiceEnabled(context)) R.string.on else R.string.off
                } else {
                    if (prefs.lockModeOn) R.string.on else R.string.off
                }
            )
        )
    }
    var showAccessibilityOverlay by remember { mutableStateOf(false) }

    AccordionSection(
        title = context.getString(R.string.gestures),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        // Swipe left app
        Box(
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        if (!swipeLeftEnabled) {
                            context.showToast(context.getString(R.string.long_press_to_enable))
                        } else {
                            onNavigateToAppList(Constants.FLAG_SET_SWIPE_LEFT_APP)
                        }
                    },
                    onLongClick = {
                        prefs.swipeLeftEnabled = !prefs.swipeLeftEnabled
                        swipeLeftEnabled = prefs.swipeLeftEnabled
                        context.showToast(
                            context.getString(if (swipeLeftEnabled) R.string.swipe_left_app_enabled else R.string.swipe_left_app_disabled)
                        )
                    },
                )
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.swipe_left_app),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = swipeLeftText,
                style = FtwTheme.typography.textSmallBold,
                color = if (swipeLeftEnabled) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                maxLines = 1,
            )
        }

        // Swipe right app
        Box(
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        if (!swipeRightEnabled) {
                            context.showToast(context.getString(R.string.long_press_to_enable))
                        } else {
                            onNavigateToAppList(Constants.FLAG_SET_SWIPE_RIGHT_APP)
                        }
                    },
                    onLongClick = {
                        prefs.swipeRightEnabled = !prefs.swipeRightEnabled
                        swipeRightEnabled = prefs.swipeRightEnabled
                        context.showToast(
                            context.getString(if (swipeRightEnabled) R.string.swipe_right_app_enabled else R.string.swipe_right_app_disabled)
                        )
                    },
                )
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.swipe_right_app),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = swipeRightText,
                style = FtwTheme.typography.textSmallBold,
                color = if (swipeRightEnabled) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans50,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                maxLines = 1,
            )
        }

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
                            showAccessibilityOverlay = true
                            if (prefs.lockModeOn) {
                                prefs.lockModeOn = false
                            }
                        } else {
                            // Pre-P: toggle admin
                            prefs.lockModeOn = !prefs.lockModeOn
                        }
                        lockText = context.getString(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                if (isAccessServiceEnabled(context)) R.string.on else R.string.off
                            } else {
                                if (prefs.lockModeOn) R.string.on else R.string.off
                            }
                        )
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
                lockText = context.getString(
                    if (isAccessServiceEnabled(context)) R.string.on else R.string.off
                )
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
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxWidth().padding(8.dp)
        ) {
            FtwText(
                text = context.getString(R.string.double_tap_lock),
                style = FtwTheme.typography.textLarge,
            )
            FtwText(
                text = context.getString(R.string.accessibility_disclosure),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.padding(top = 16.dp),
            )
            androidx.compose.foundation.layout.Row(
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    FtwText(
                        text = context.getString(R.string.not_working),
                        style = FtwTheme.typography.textSmall,
                        modifier = Modifier
                            .clickable { context.openUrl(Constants.URL_DOUBLE_TAP) }
                            .padding(vertical = 4.dp),
                    )
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                FtwText(
                    text = context.getString(R.string.close),
                    style = FtwTheme.typography.textSmallBold,
                    modifier = Modifier
                        .clickable { onClose() }
                        .padding(vertical = 4.dp, horizontal = 20.dp),
                )
                FtwText(
                    text = if (isAccessServiceEnabled(context)) context.getString(R.string.disable) else context.getString(R.string.enable),
                    style = FtwTheme.typography.textSmallBold,
                    modifier = Modifier
                        .clickable { onEnable() }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}
