package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.HealthSteps
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.launch

private enum class GlanceItem(val key: String) {
    BATTERY("battery"), SPEND("spend"), ALARM("alarm"), STEPS("steps");

    companion object {
        private val ALL = entries.associateBy { it.key }
        private val DEFAULT_ORDER = listOf(BATTERY, SPEND, ALARM, STEPS)

        fun fromOrderString(s: String): List<GlanceItem> {
            val parsed = s.split(",").mapNotNull { ALL[it.trim()] }
            val missing = DEFAULT_ORDER.filter { it !in parsed }
            return parsed + missing
        }

        fun toOrderString(items: List<GlanceItem>): String = items.joinToString(",") { it.key }
    }
}

@Composable
fun GlanceSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    prefs: Prefs,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var batteryOn by remember { mutableStateOf(prefs.glanceShowBattery) }
    var spendOn by remember { mutableStateOf(prefs.glanceShowSpend) }
    var alarmOn by remember { mutableStateOf(prefs.glanceShowAlarm) }
    var stepsOn by remember { mutableStateOf(prefs.glanceShowSteps) }

    val items = remember {
        androidx.compose.runtime.mutableStateListOf(
            *GlanceItem.fromOrderString(prefs.glanceItemOrder).toTypedArray()
        )
    }

    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var rowHeightPx by remember { mutableFloatStateOf(0f) }

    AccordionSection(title = "Glance bar", expanded = expanded, onToggle = onToggle) {
        items.forEachIndexed { index, item ->
            val isDragging = draggingIndex == index
            val isOn = when (item) {
                GlanceItem.BATTERY -> batteryOn
                GlanceItem.SPEND -> spendOn
                GlanceItem.ALARM -> alarmOn
                GlanceItem.STEPS -> stepsOn
            }
            val label = when (item) {
                GlanceItem.BATTERY -> "Battery"
                GlanceItem.SPEND -> "Today's spend"
                GlanceItem.ALARM -> "Next alarm"
                GlanceItem.STEPS -> "Steps (Health Connect)"
            }
            val iconRes = when (item) {
                GlanceItem.BATTERY -> R.drawable.ic_battery
                GlanceItem.ALARM -> R.drawable.ic_alarm
                GlanceItem.STEPS -> R.drawable.ic_steps
                GlanceItem.SPEND -> null
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(if (isDragging) 1f else 0f)
                    .graphicsLayer { translationY = if (isDragging) dragOffsetY else 0f }
                    .onGloballyPositioned { coords ->
                        if (coords.size.height > 0) rowHeightPx = coords.size.height.toFloat()
                    }
                    .clickable {
                        when (item) {
                            GlanceItem.BATTERY -> {
                                prefs.glanceShowBattery = !prefs.glanceShowBattery
                                batteryOn = prefs.glanceShowBattery
                            }
                            GlanceItem.SPEND -> {
                                prefs.glanceShowSpend = !prefs.glanceShowSpend
                                spendOn = prefs.glanceShowSpend
                            }
                            GlanceItem.ALARM -> {
                                prefs.glanceShowAlarm = !prefs.glanceShowAlarm
                                alarmOn = prefs.glanceShowAlarm
                            }
                            GlanceItem.STEPS -> {
                                if (stepsOn) {
                                    prefs.glanceShowSteps = false
                                    stepsOn = false
                                } else {
                                    if (!HealthSteps.isAvailable(context)) {
                                        context.showToast("Install Health Connect to enable steps")
                                    } else {
                                        scope.launch {
                                            if (HealthSteps.hasPermission(context)) {
                                                prefs.glanceShowSteps = true
                                                stepsOn = true
                                            } else {
                                                context.startActivity(
                                                    Intent(
                                                        context,
                                                        com.vkpdeveloper.ftw.helper.HealthPermissionActivity::class.java,
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(index) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggingIndex = index
                                dragOffsetY = 0f
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragOffsetY += dragAmount.y
                                val h = rowHeightPx.takeIf { it > 0f } ?: return@detectDragGesturesAfterLongPress
                                while (dragOffsetY > h / 2f && draggingIndex < items.size - 1) {
                                    val from = draggingIndex
                                    items.add(from + 1, items.removeAt(from))
                                    dragOffsetY -= h
                                    draggingIndex = from + 1
                                }
                                while (dragOffsetY < -h / 2f && draggingIndex > 0) {
                                    val from = draggingIndex
                                    items.add(from - 1, items.removeAt(from))
                                    dragOffsetY += h
                                    draggingIndex = from - 1
                                }
                            },
                            onDragEnd = {
                                prefs.glanceItemOrder = GlanceItem.toOrderString(items.toList())
                                draggingIndex = -1
                                dragOffsetY = 0f
                            },
                            onDragCancel = {
                                draggingIndex = -1
                                dragOffsetY = 0f
                            },
                        )
                    }
                    .padding(vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (iconRes != null) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            tint = FtwTheme.colors.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    FtwText(text = label, style = FtwTheme.typography.textSmall)
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FtwText(
                        text = context.getString(if (isOn) R.string.on else R.string.off),
                        style = FtwTheme.typography.textSmallBold,
                    )
                    Spacer(Modifier.width(8.dp))
                    FtwText(
                        text = "≡",
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primary.copy(alpha = 0.35f),
                    )
                }
            }
        }
    }
}
