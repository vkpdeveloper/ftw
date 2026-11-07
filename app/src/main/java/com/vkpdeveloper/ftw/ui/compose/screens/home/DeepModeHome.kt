package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * What the deep mode timer shows. Whole minutes only, so the screen changes
 * once a minute instead of ticking every second.
 */
object DeepModeClock {

    private const val MINUTE_MS = 60_000L

    /** One number and its unit, such as 25 and "min". */
    data class Part(val value: Int, val unit: String)

    fun parts(elapsedMillis: Long): List<Part> {
        val minutes = elapsedMillis.coerceAtLeast(0L) / MINUTE_MS
        val hours = (minutes / 60).toInt()
        val rest = (minutes % 60).toInt()
        return when {
            hours == 0 -> listOf(Part(rest, "min"))
            rest == 0 -> listOf(Part(hours, "h"))
            else -> listOf(Part(hours, "h"), Part(rest, "min"))
        }
    }

    /** Time until [parts] next changes. */
    fun millisToNextChange(elapsedMillis: Long): Long =
        MINUTE_MS - elapsedMillis.coerceAtLeast(0L) % MINUTE_MS

    fun spoken(elapsedMillis: Long): String = parts(elapsedMillis).joinToString(" ") { part ->
        when (part.unit) {
            "h" -> if (part.value == 1) "1 hour" else "${part.value} hours"
            else -> if (part.value == 1) "1 minute" else "${part.value} minutes"
        }
    }
}

/**
 * Home while deep mode is on: time in the session so far, in place of the
 * apps. Hold it to end the session; swipe down for the notification shade.
 */
@Composable
fun DeepModeTimer(
    startedAt: Long,
    onEnd: () -> Unit,
    onSwipeDown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Wakes only when the shown minute changes, and only while home is on screen.
    LaunchedEffect(startedAt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(DeepModeClock.millisToNextChange(now - startedAt))
            }
        }
    }
    val elapsed = now - startedAt
    val number = FtwTheme.typography.timeText
    val unit = FtwTheme.typography.dateText

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .ftwGestures(FtwGestures(onLongClick = onEnd, onSwipeDown = onSwipeDown))
                .clearAndSetSemantics {
                    contentDescription = "Deep mode, ${DeepModeClock.spoken(elapsed)}"
                    onLongClick(label = "End deep mode") {
                        onEnd()
                        true
                    }
                },
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                DeepModeClock.parts(elapsed).forEachIndexed { index, part ->
                    FtwText(
                        text = part.value.toString(),
                        glow = true,
                        style = number,
                        modifier = Modifier
                            .alignByBaseline()
                            .padding(start = if (index == 0) 0.dp else 14.dp),
                    )
                    FtwText(
                        text = part.unit,
                        glow = true,
                        style = unit,
                        alpha = 0.6f,
                        modifier = Modifier
                            .alignByBaseline()
                            .padding(start = 6.dp),
                    )
                }
            }
            FtwText(
                text = "Deep mode",
                style = FtwTheme.typography.textSmall,
                alpha = 0.5f,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
