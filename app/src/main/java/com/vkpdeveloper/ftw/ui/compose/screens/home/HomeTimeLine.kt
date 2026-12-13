package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Home's "9:41 · Tue 13 Dec · 82%": what is shown, and what TalkBack reads. */
data class HomeTimeLineText(val text: String, val spoken: String) {
    companion object {
        private const val SEPARATOR = " · "

        fun build(
            now: Long,
            battery: Int?,
            is24Hour: Boolean,
            locale: Locale = Locale.getDefault(),
            zone: TimeZone = TimeZone.getDefault(),
        ): HomeTimeLineText {
            fun format(pattern: String) = SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(now))
            val time = format(if (is24Hour) "H:mm" else "h:mm")
            val date = format("EEE d MMM")
            val charge = battery?.let { "$it%" }
            return HomeTimeLineText(
                text = listOfNotNull(time, date, charge).joinToString(SEPARATOR),
                spoken = listOfNotNull(time, date, charge?.let { "battery $it" }).joinToString(", "),
            )
        }

        /** Charge in percent from the battery broadcast's level and scale, or null when it has none. */
        fun percent(level: Int, scale: Int): Int? =
            if (level < 0 || scale <= 0) null else (level * 100 / scale).coerceIn(0, 100)
    }
}

/**
 * The small time, date and battery line at the top of home. A tap opens the
 * clock. While it shows, it follows the minute tick and the battery broadcast,
 * both of which the system sends anyway, and it stops listening as soon as
 * home leaves the screen.
 */
@Composable
fun HomeTimeLine(visible: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        // Below the status bar when it shows, and clear of a camera cutout when it doesn't.
        modifier = modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)),
    ) {
        val line = rememberTimeLine()
        FtwText(
            text = line.text,
            glow = true,
            style = FtwTheme.typography.textSmall,
            alpha = TIME_LINE_ALPHA,
            maxLines = 1,
            modifier = Modifier
                .clearAndSetSemantics {
                    contentDescription = line.spoken
                    role = Role.Button
                    onClick(label = "Open clock") {
                        onOpen()
                        true
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpen,
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun rememberTimeLine(): HomeTimeLineText {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var battery by remember { mutableStateOf<Int?>(null) }
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_BATTERY_CHANGED) battery = batteryPercent(intent)
                else now = System.currentTimeMillis()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        now = System.currentTimeMillis()
        // The battery broadcast is sticky: registering hands back the current level at once.
        context.registerReceiver(receiver, filter)?.let { battery = batteryPercent(it) }
        onStopOrDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    val is24Hour = DateFormat.is24HourFormat(context)
    return remember(now, battery, is24Hour) { HomeTimeLineText.build(now, battery, is24Hour) }
}

private fun batteryPercent(intent: Intent): Int? = HomeTimeLineText.percent(
    level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
    scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
)

private const val TIME_LINE_ALPHA = 0.7f
