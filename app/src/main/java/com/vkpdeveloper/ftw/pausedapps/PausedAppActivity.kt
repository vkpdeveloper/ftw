package com.vkpdeveloper.ftw.pausedapps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.UserHandle
import androidx.activity.compose.setContent
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.goHome
import com.vkpdeveloper.ftw.helper.openAppMain
import com.vkpdeveloper.ftw.helper.rememberAnimationsOff
import com.vkpdeveloper.ftw.helper.userSerial
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * The wait screen for a paused app. Reached from the drawer, and from the
 * accessibility service whenever a paused app surfaces through any other door
 * (Play Store "Open", Settings, recents, a notification) before its wait is
 * over. Tapping "Never mind" is the primary action on purpose: an easy exit is
 * what makes the pause work.
 */
class PausedAppActivity : AppCompatActivity() {

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale *= Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(Prefs(this).appTheme)
        super.onCreate(savedInstanceState)

        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        if (packageName.isNullOrBlank()) {
            finish()
            return
        }
        val label = intent.getStringExtra(EXTRA_LABEL) ?: packageName
        val userSerial = intent.getLongExtra(EXTRA_USER_SERIAL, -1L)
        val store = PausedAppsStore(this)
        // Only a deliberate open (drawer, search) starts the wait. When the
        // service raises this screen over an app whose open time ran out, the
        // user has to ask again from the launcher.
        if (!intent.getBooleanExtra(EXTRA_FROM_SERVICE, false)) store.request(packageName)

        setContent {
            FtwTheme {
                ToastHost()
                PausedAppScreen(
                    label = label,
                    store = store,
                    packageName = packageName,
                    onNeverMind = {
                        goHome()
                        finish()
                    },
                    onOpen = {
                        openAppMain(packageName, userSerial)
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_USER_SERIAL = "user_serial"
        private const val EXTRA_FROM_SERVICE = "from_service"

        fun intent(
            context: Context,
            packageName: String,
            label: String?,
            user: UserHandle?,
            fromService: Boolean = false,
        ): Intent =
            Intent(context, PausedAppActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_LABEL, label)
                .putExtra(EXTRA_USER_SERIAL, context.userSerial(user))
                .putExtra(EXTRA_FROM_SERVICE, fromService)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun componentName(context: Context): ComponentName =
            ComponentName(context, PausedAppActivity::class.java)
    }
}

@Composable
private fun PausedAppScreen(
    label: String,
    store: PausedAppsStore,
    packageName: String,
    onNeverMind: () -> Unit,
    onOpen: () -> Unit,
) {
    var state by remember { mutableStateOf(store.state(packageName)) }
    var tick by remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                state = store.state(packageName)
                tick++
                delay(1_000)
            }
        }
    }
    val current = state

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryInverse)
            .padding(horizontal = 28.dp, vertical = 48.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(text = label, style = FtwTheme.typography.textLarge)
            Spacer(Modifier.height(12.dp))
            val status = when (current) {
                is PausedAppGate.State.Waiting -> "Opens in ${formatRemaining(current.remainingMillis)}"
                is PausedAppGate.State.Unlocked -> "Open for ${formatRemaining(current.untilMillis - System.currentTimeMillis())}"
                PausedAppGate.State.Locked -> "Time is up. Open it again from the launcher to start a new wait."
            }
            // While it waits, a slow ring breathes around the countdown: four seconds in, four out.
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = RING_SIZE),
                contentAlignment = Alignment.Center,
            ) {
                if (current is PausedAppGate.State.Waiting) BreathingRing(Modifier.matchParentSize())
                FtwText(
                    text = status,
                    style = FtwTheme.typography.textMedium,
                    color = FtwTheme.colors.primaryTrans50,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            Spacer(Modifier.height(56.dp))
            FtwText(
                text = "Never mind",
                style = FtwTheme.typography.textLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNeverMind)
                    .padding(vertical = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (current is PausedAppGate.State.Unlocked) {
                Spacer(Modifier.height(8.dp))
                FtwText(
                    text = "Open",
                    style = FtwTheme.typography.textMedium,
                    color = FtwTheme.colors.primaryTrans50,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpen)
                        .padding(vertical = 12.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            } else if (current is PausedAppGate.State.Waiting) {
                Spacer(Modifier.height(8.dp))
                FtwText(
                    text = "You can leave. Come back when it is ready.",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans50,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                )
            }
        }
    }
}

private val RING_SIZE = 200.dp
private const val BREATH_MS = 4_000

/** A thin ring that grows on the in-breath and shrinks on the out-breath. Still when animations are off. */
@Composable
private fun BreathingRing(modifier: Modifier) {
    val ink = FtwTheme.colors.primary
    val still = rememberAnimationsOff()
    val breathing = if (still) {
        null
    } else {
        rememberInfiniteTransition(label = "breath").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(BREATH_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "breathIn",
        )
    }
    Canvas(modifier = modifier) {
        // Read while drawing, so a frame only redraws the ring and never recomposes it.
        val breath = breathing?.value ?: 1f
        val full = minOf(size.width, size.height) / 2f - 2.dp.toPx()
        drawCircle(
            color = ink.copy(alpha = 0.12f + 0.16f * breath),
            radius = full * (0.78f + 0.22f * breath),
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

private fun formatRemaining(millis: Long): String {
    val totalSeconds = (millis + 999) / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
