package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.HealthSteps
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.launch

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

    AccordionSection(title = "Glance bar", expanded = expanded, onToggle = onToggle) {
        // Battery
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { prefs.glanceShowBattery = !prefs.glanceShowBattery; batteryOn = prefs.glanceShowBattery }
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            Row(
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_battery),
                    contentDescription = null,
                    tint = FtwTheme.colors.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                FtwText(text = "Battery", style = FtwTheme.typography.textSmall)
            }
            FtwText(
                text = context.getString(if (batteryOn) R.string.on else R.string.off),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        // Today's spend
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { prefs.glanceShowSpend = !prefs.glanceShowSpend; spendOn = prefs.glanceShowSpend }
                .padding(vertical = 8.dp)
        ) {
            FtwText(
                text = "Today's spend",
                style = FtwTheme.typography.textSmall,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            FtwText(
                text = context.getString(if (spendOn) R.string.on else R.string.off),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        // Next alarm
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable { prefs.glanceShowAlarm = !prefs.glanceShowAlarm; alarmOn = prefs.glanceShowAlarm }
                .padding(vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_alarm),
                    contentDescription = null,
                    tint = FtwTheme.colors.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                FtwText(text = "Next alarm", style = FtwTheme.typography.textSmall)
            }
            FtwText(
                text = context.getString(if (alarmOn) R.string.on else R.string.off),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }

        // Steps
        Box(
            modifier = Modifier.fillMaxWidth()
                .clickable {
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
                                        Intent(context, com.vkpdeveloper.ftw.helper.HealthPermissionActivity::class.java)
                                    )
                                }
                            }
                        }
                    }
                }
                .padding(vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_steps),
                    contentDescription = null,
                    tint = FtwTheme.colors.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                FtwText(text = "Steps (Health Connect)", style = FtwTheme.typography.textSmall)
            }
            FtwText(
                text = context.getString(if (stepsOn) R.string.on else R.string.off),
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
    }
}
