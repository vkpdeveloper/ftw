package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import android.speech.SpeechRecognizer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.voice.AndroidSpeechEngine
import com.vkpdeveloper.ftw.chatgpt.voice.DemoSpeechEngine
import com.vkpdeveloper.ftw.chatgpt.voice.Dictation
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlin.math.exp
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * The circle beside the message box. The mic shows while the box is empty
 * and turns into Send once there is something to send; while recording it is
 * Done. A reply streaming keeps it Stop, and a closed chat keeps Close when
 * the phone can't do speech.
 */
internal fun composerAction(
    voice: Dictation.Phase?,
    isResponding: Boolean,
    hasDraft: Boolean,
    sendBlocked: Boolean,
    canClose: Boolean,
): Pair<ComposerAction, Boolean> = when {
    voice == Dictation.Phase.RECORDING -> ComposerAction.DONE to true
    voice == Dictation.Phase.FINISHING -> ComposerAction.DONE to false
    isResponding -> ComposerAction.STOP to true
    hasDraft && !sendBlocked -> ComposerAction.SEND to true
    // Out of messages still lets the mic fill the box; only Send waits.
    !hasDraft && voice != null -> ComposerAction.MIC to true
    canClose -> ComposerAction.CLOSE to true
    else -> ComposerAction.SEND to false
}

/**
 * Voice input for one composer, or null when the phone has no speech
 * service. [onText] gets the whole transcript once the user taps Done.
 * Leaving the app while recording keeps what was said so far.
 */
@Composable
internal fun rememberDictation(onText: (String) -> Unit): Dictation? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestOnText by rememberUpdatedState(onText)
    val demo = remember { DemoSpeechEngine.isOn(context) }
    val available = remember { demo || SpeechRecognizer.isRecognitionAvailable(context) }
    if (!available) return null
    val dictation = remember {
        Dictation(
            scope = scope,
            newEngine = { if (demo) DemoSpeechEngine(scope) else AndroidSpeechEngine(context) },
            onText = { latestOnText(it) },
            onProblem = { FtwToast.show(context, ToastMessage(it)) },
        )
    }
    DisposableEffect(dictation) { onDispose { dictation.cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dictation.stop() }
    return dictation
}

/**
 * What the message pill shows while recording: cancel, the live audio and
 * the time. After Done it says Transcribing until the words land in the box.
 */
@Composable
internal fun RecordingPill(dictation: Dictation, onCancel: () -> Unit) {
    val context = LocalContext.current
    val recording = dictation.phase == Dictation.Phase.RECORDING
    Row(
        modifier = Modifier.height(DOCK_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .padding(start = 4.dp)
                .size(44.dp)
                .clip(CircleShape)
                .clickable(onClickLabel = "Cancel recording", role = Role.Button) {
                    context.hapticTick()
                    onCancel()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_close),
                contentDescription = "Cancel",
                tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (recording) {
                AudioBars(dictation, Modifier.height(WAVE_HEIGHT))
            } else {
                FtwText(
                    text = "Transcribing...",
                    style = FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.95f),
                    color = FtwTheme.colors.primary.copy(alpha = 0.55f),
                    maxLines = 1,
                )
            }
        }
        Elapsed(dictation, recording)
    }
}

@Composable
private fun Elapsed(dictation: Dictation, recording: Boolean) {
    var seconds by remember { mutableLongStateOf(0L) }
    // Ticks once a second while recording; still afterwards.
    LaunchedEffect(recording) {
        while (recording) {
            val elapsed = System.currentTimeMillis() - dictation.startedAt
            seconds = elapsed / 1000
            delay(1000 - elapsed % 1000)
        }
    }
    FtwText(
        text = "%d:%02d".format(seconds / 60, seconds % 60),
        style = FtwTheme.typography.textSmall.copy(
            fontSize = FtwTheme.typography.textSmall.fontSize * 0.9f,
            fontFeatureSettings = "tnum",
        ),
        color = FtwTheme.colors.primary.copy(alpha = 0.55f),
        maxLines = 1,
        modifier = Modifier.padding(start = 12.dp, end = 20.dp),
    )
}

/**
 * The voice as bars moving right to left, newest at the right edge. Each
 * frame eases toward the recognizer's latest loudness (quick to rise, slow to
 * fall) so it reads calm, and a new bar is laid down every [BAR_SECONDS].
 * Frames run only while this is on screen during a recording; silence draws
 * flat dots, never made-up motion.
 */
@Composable
private fun AudioBars(dictation: Dictation, modifier: Modifier = Modifier) {
    val history = remember { BarHistory() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dictation) {
        var last = 0L
        var smooth = 0f
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                val target = dictation.level
                val tau = if (target > smooth) RISE_SECONDS else FALL_SECONDS
                smooth += (target - smooth) * (1f - exp(-dt / tau))
                history.advance(dt / BAR_SECONDS, smooth)
                frame = now
            }
        }
    }
    val color = FtwTheme.colors.primary
    Canvas(modifier = modifier.fillMaxWidth()) {
        // Read here so a new frame redraws without recomposing.
        frame
        val step = BAR_STEP.toPx()
        val stroke = BAR_WIDTH.toPx()
        val minHeight = stroke
        val maxHeight = size.height
        val midY = size.height / 2
        val fadeWidth = size.width * 0.18f
        val count = (size.width / step).toInt() + 2
        for (i in 0 until count) {
            val x = size.width - stroke / 2 - (i + history.offset) * step
            if (x < stroke / 2) break
            val value = history.value(i)
            val h = max(minHeight, minHeight + (maxHeight - minHeight) * value)
            val fade = (x / fadeWidth).coerceIn(0f, 1f)
            drawLine(
                color = color.copy(alpha = 0.85f * fade),
                start = Offset(x, midY - h / 2 + stroke / 2),
                end = Offset(x, midY + h / 2 - stroke / 2),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Newest-first loudness of the bars on screen, plus how far the newest has slid in. */
private class BarHistory {
    private val values = FloatArray(MAX_BARS)
    private var head = 0
    // 0 to 1: how far toward the next bar the row has scrolled.
    var offset = 0f
        private set

    fun advance(bars: Float, level: Float) {
        offset += bars
        while (offset >= 1f) {
            head = (head + 1) % MAX_BARS
            values[head] = level
            offset -= 1f
        }
        // The bar coming in tracks the voice until it is laid down.
        values[head] = max(values[head], level)
    }

    fun value(age: Int): Float = if (age >= MAX_BARS) 0f else values[(head - age + MAX_BARS) % MAX_BARS]
}

private val WAVE_HEIGHT = 26.dp
private val BAR_WIDTH = 2.5.dp
private val BAR_STEP = 5.dp
private const val BAR_SECONDS = 0.07f
private const val RISE_SECONDS = 0.05f
private const val FALL_SECONDS = 0.16f
private const val MAX_BARS = 128
