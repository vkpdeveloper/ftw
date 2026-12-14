package com.vkpdeveloper.ftw.link

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.delay

/**
 * Two ways in. [ACTION_TOGGLE] (the tile, the connection notification, a
 * computer's ask) shows nothing: it asks for mic access if needed, turns the
 * mic on and closes, because Android starts a mic service only while the app
 * is in front. [ACTION_PAD] is the hold-to-talk pad: hold to talk, let go to
 * stop; double-tap to keep it on, tap again to stop.
 */
class PhoneMicActivity : ComponentActivity() {
    private val pad = MicPad()
    private var mode by mutableStateOf(MicPad.Mode.OFF)
    private var afterPermission: (() -> Unit)? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val next = afterPermission
        afterPermission = null
        if (granted) next?.invoke() else if (intent?.action == ACTION_TOGGLE) finish()
    }

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale *= Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == ACTION_TOGGLE) {
            if (savedInstanceState == null) withMic { turnOn() }
            return
        }
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        FtwStyleController.init(prefs)
        syncFromMic()
        setContent {
            FtwTheme(darkTheme = true) { Pad() }
        }
    }

    private fun turnOn() {
        PhoneMic.start(this, hold = false, fingerprint = intent?.getStringExtra(EXTRA_FINGERPRINT))
        finish()
    }

    private fun withMic(block: () -> Unit) {
        if (PhoneMic.canRecord(this)) return block()
        afterPermission = block
        permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun syncFromMic() {
        val state = PhoneMic.state.value
        val hold = (state as? PhoneMic.State.On)?.hold ?: (state as? PhoneMic.State.Starting)?.hold ?: false
        pad.sync(on = state != PhoneMic.State.Off, hold = hold)
        mode = pad.mode
    }

    private fun act(action: MicPad.Act) {
        when (action) {
            MicPad.Act.START -> if (!PhoneMic.start(this, hold = true)) pad.sync(on = false, hold = false)
            MicPad.Act.LOCK -> PhoneMic.lock()
            MicPad.Act.STOP -> PhoneMic.stop(this)
            MicPad.Act.NONE -> Unit
        }
        mode = pad.mode
    }

    override fun onStop() {
        // A finger on the pad can't stay down once the pad is gone.
        if (intent?.action != ACTION_TOGGLE && (pad.mode == MicPad.Mode.HOLDING || pad.mode == MicPad.Mode.WAITING)) {
            pad.sync(on = false, hold = false)
            mode = pad.mode
            PhoneMic.stop(this)
        }
        super.onStop()
    }

    @Composable
    private fun Pad() {
        val colors = FtwTheme.colors
        val type = FtwTheme.typography
        val haptic = LocalHapticFeedback.current
        val micState by PhoneMic.state.collectAsState()
        val target = remember(micState) { PhoneMic.target(this) }
        LaunchedEffect(micState) {
            if (micState == PhoneMic.State.Off && pad.mode != MicPad.Mode.OFF) syncFromMic()
            if (micState is PhoneMic.State.On && pad.mode == MicPad.Mode.OFF) syncFromMic()
        }
        LaunchedEffect(mode) {
            if (mode == MicPad.Mode.WAITING) {
                delay(MicPad.DOUBLE_MS)
                act(pad.tick(SystemClock.elapsedRealtime()))
            }
        }
        val on = mode != MicPad.Mode.OFF
        val live = micState is PhoneMic.State.On
        val title = when (val s = micState) {
            is PhoneMic.State.On -> "Mic on for ${s.computer}"
            is PhoneMic.State.Starting -> "Connecting to ${s.computer}"
            PhoneMic.State.Off -> target?.let { "Phone mic for ${it.peerName}" } ?: "Phone mic"
        }
        val hint = when {
            target == null && !on -> "Connect a computer and turn on \"Use the phone as a mic\" for it in Settings > Computers"
            mode == MicPad.Mode.HOLDING -> "Talking. Let go to stop"
            mode == MicPad.Mode.WAITING -> "Tap again to keep it on"
            mode == MicPad.Mode.LOCKED -> "Staying on. Tap to stop"
            else -> "Hold to talk. Double-tap to keep it on"
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(title, style = type.textLarge, color = colors.primary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(48.dp))
                Box(
                    Modifier
                        .size(220.dp)
                        .background(if (live) colors.primary else colors.primaryShade, CircleShape)
                        .border(2.dp, colors.primaryTrans50, CircleShape)
                        .pointerInput(target != null) {
                            awaitEachGesture {
                                awaitFirstDown()
                                if (target == null && pad.mode == MicPad.Mode.OFF) return@awaitEachGesture
                                if (!PhoneMic.canRecord(this@PhoneMicActivity)) {
                                    withMic { }
                                    return@awaitEachGesture
                                }
                                val pressed = pad.press(SystemClock.elapsedRealtime())
                                if (pressed != MicPad.Act.NONE) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                act(pressed)
                                waitForUpOrCancellation()
                                val released = pad.release(SystemClock.elapsedRealtime())
                                if (released == MicPad.Act.STOP) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                act(released)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_hi_mic),
                        contentDescription = if (on) "Stop the phone mic" else "Hold to talk",
                        tint = if (live) colors.primaryInverse else colors.primary,
                        modifier = Modifier.size(72.dp),
                    )
                }
                Spacer(Modifier.height(32.dp))
                Text(hint, style = type.textSmall, color = colors.primaryTrans80, textAlign = TextAlign.Center)
                Spacer(Modifier.height(48.dp))
                if (target == null && !on) {
                    Text(
                        "Open Settings > Computers",
                        style = type.textSmallBold,
                        color = colors.primary,
                        modifier = Modifier.clickable {
                            runCatching { startActivity(AssistantHandoff.intent(this@PhoneMicActivity, AssistantHandoff.COMPUTERS_SETTINGS)) }
                            finish()
                        }.padding(12.dp),
                    )
                }
                Text(
                    "Close",
                    style = type.textSmall,
                    color = colors.primaryTrans80,
                    modifier = Modifier.clickable { finish() }.padding(12.dp),
                )
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.vkpdeveloper.ftw.link.MIC_TOGGLE"
        const val ACTION_PAD = "com.vkpdeveloper.ftw.link.MIC_PAD"
        const val EXTRA_FINGERPRINT = "fingerprint"

        fun toggle(context: Context, fingerprint: String?): Intent = Intent(context, PhoneMicActivity::class.java)
            .setAction(ACTION_TOGGLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .apply { if (fingerprint != null) putExtra(EXTRA_FINGERPRINT, fingerprint) }

        fun pad(context: Context): Intent = Intent(context, PhoneMicActivity::class.java)
            .setAction(ACTION_PAD)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
