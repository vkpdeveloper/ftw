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
import com.vkpdeveloper.ftw.wellbeing.FocusSentence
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
    /** A timed session counts down to this and calls [onTimeUp] there. */
    endsAt: Long? = null,
    onTimeUp: () -> Unit = {},
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Wakes only when the shown minute changes, and only while home is on screen.
    LaunchedEffect(startedAt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                if (endsAt != null && now >= endsAt) {
                    onTimeUp()
                    break
                }
                val toNext = if (endsAt != null) (endsAt - now) % 60_000L + 1 else DeepModeClock.millisToNextChange(now - startedAt)
                delay(toNext)
            }
        }
    }
    // Counting down shows the minute it is in, so 2 h 14 reads until 2 h 13 min 0 s.
    val elapsed = if (endsAt != null) (endsAt - now + 59_999L).coerceAtLeast(0L) else now - startedAt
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
                    contentDescription = if (endsAt != null) {
                        "Deep mode until ${FocusSentence.clock(endsAt)}, ${DeepModeClock.spoken(elapsed)} left"
                    } else {
                        "Deep mode, ${DeepModeClock.spoken(elapsed)}"
                    }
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
            if (endsAt != null) {
                FtwText(text = "left", style = unit, alpha = 0.6f)
            }
            FtwText(
                text = if (endsAt != null) "Deep mode until ${FocusSentence.clock(endsAt)}" else "Deep mode",
                style = FtwTheme.typography.textSmall,
                alpha = 0.5f,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
