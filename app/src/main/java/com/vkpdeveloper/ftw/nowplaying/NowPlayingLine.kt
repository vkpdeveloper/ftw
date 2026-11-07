package com.vkpdeveloper.ftw.nowplaying

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SwitchRow
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.delay

/** Height of the line, which home content above the dock makes room for. */
val NOW_PLAYING_HEIGHT = 48.dp

/** Space between the line and the top of the dock. */
val NOW_PLAYING_DOCK_GAP = 4.dp

private val BUTTON_SIZE = 48.dp
private val ICON_SIZE = 22.dp
private const val PAUSED_ALPHA = 0.6f

/**
 * The session home should show right now, or null. Follows media sessions
 * only while the setting is on and home is started, so nothing stays
 * registered while home is out of sight.
 */
@Composable
fun rememberNowPlaying(): NowPlayingSession? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val enabled = rememberSettingOn(context)
    var sessions by remember { mutableStateOf(emptyList<NowPlayingSession>()) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    DisposableEffect(enabled, lifecycleOwner) {
        if (!enabled) {
            sessions = emptyList()
            return@DisposableEffect onDispose {}
        }
        val watcher = NowPlayingWatcher(context) {
            sessions = it
            now = SystemClock.elapsedRealtime()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> watcher.start()
                Lifecycle.Event.ON_STOP -> {
                    watcher.stop()
                    sessions = emptyList()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            watcher.stop()
            sessions = emptyList()
        }
    }

    val shown = NowPlayingRule.pick(sessions, now) { it.track }
    // One wake-up when a paused session's time is up, not a poll.
    val hidesAt = shown?.track?.let(NowPlayingRule::hidesAt)
    LaunchedEffect(hidesAt) {
        if (hidesAt == null) return@LaunchedEffect
        delay(hidesAt - SystemClock.elapsedRealtime())
        now = SystemClock.elapsedRealtime()
    }
    return shown
}

/** The setting, kept live: it can change in Settings, a config reload or a restore. */
@Composable
private fun rememberSettingOn(context: Context): Boolean {
    val prefs = remember(context) { Prefs(context) }
    var on by remember { mutableStateOf(prefs.nowPlayingEnabled) }
    DisposableEffect(prefs) {
        // Same file Prefs wraps. Held here so the weakly kept listener lives.
        val file = context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> on = prefs.nowPlayingEnabled }
        file.registerOnSharedPreferenceChangeListener(listener)
        on = prefs.nowPlayingEnabled
        onDispose { file.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return on
}

/**
 * One quiet line above the dock: title and artist, then previous, play or
 * pause, and next. Tapping the words opens the player. [onOpenApp] is home's
 * usual way of opening an app, used when the player can't be opened straight
 * to what's playing, or when Paused apps or deep mode should have a say.
 */
@Composable
fun NowPlayingLine(
    session: NowPlayingSession?,
    visible: Boolean,
    onOpenApp: (packageName: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Kept so the line can fade out with its words still on it.
    var last by remember { mutableStateOf(session) }
    if (session != null) last = session
    AnimatedVisibility(
        visible = visible && session != null,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val current = last ?: return@AnimatedVisibility
        val track = current.track ?: return@AnimatedVisibility
        val controls = current.controller.transportControls
        val context = LocalContext.current
        val lineAlpha by animateFloatAsState(if (track.playing) 1f else PAUSED_ALPHA, tween(200), label = "nowPlayingAlpha")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(NOW_PLAYING_HEIGHT)
                // Lines the words up with the search icon and the last button
                // with the view button below.
                .padding(start = 20.dp, end = 22.dp)
                .alpha(lineAlpha),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .clickable(onClickLabel = "Open player", role = Role.Button) {
                        openPlayer(context, current, onOpenApp)
                    }
                    .padding(start = 16.dp, end = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                TrackText(track)
            }
            ControlButton(R.drawable.ic_hi_previous, "Previous", enabled = track.canPrevious) { controls.skipToPrevious() }
            if (track.playing) {
                ControlButton(R.drawable.ic_hi_pause, "Pause") { controls.pause() }
            } else {
                ControlButton(R.drawable.ic_hi_play, "Play") { controls.play() }
            }
            ControlButton(R.drawable.ic_hi_next, "Next", enabled = track.canNext) { controls.skipToNext() }
        }
    }
}

@Composable
private fun TrackText(track: NowPlaying) {
    val base = FtwTheme.typography.textSmall
    val ink = FtwTheme.colors.primary
    val text = buildAnnotatedString {
        append(track.title)
        if (track.artist.isNotBlank()) {
            withStyle(SpanStyle(color = ink.copy(alpha = ink.alpha * 0.55f))) {
                append("  ·  ")
                append(track.artist)
            }
        }
    }
    Text(
        text = text,
        // The size of the dock's "Search apps" label.
        style = base.copy(fontSize = base.fontSize * 0.9f, color = ink),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ControlButton(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(BUTTON_SIZE)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = FtwTheme.colors.primary.copy(alpha = if (enabled) 0.85f else 0.3f),
            modifier = Modifier.size(ICON_SIZE),
        )
    }
}

private fun openPlayer(context: Context, session: NowPlayingSession, onOpenApp: (String) -> Unit) {
    val pkg = session.controller.packageName
    val gated = !PausedAppsStore(context).isAllowed(pkg) ||
        (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(pkg))
    val playerScreen = session.controller.sessionActivity
    if (gated || playerScreen == null || !playerScreen.sendFromHome()) onOpenApp(pkg)
}

/**
 * The player made this intent, usually from the background. Since Android 14
 * the sender has to lend its own right to start activities, which home has
 * while it's on screen.
 */
private fun PendingIntent.sendFromHome(): Boolean = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
        } else {
            @Suppress("DEPRECATION")
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        }
        val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
        send(null, 0, null, null, null, null, options)
    } else {
        send()
    }
    true
} catch (_: PendingIntent.CanceledException) {
    false
}

/**
 * The Settings switch. Reading media sessions needs notification access, so
 * turning it on without access goes to the grant first, and the setting turns
 * on only once access is there when the user comes back.
 */
@Composable
fun NowPlayingRow(prefs: Prefs, onEnable: EnableCapability) {
    val context = LocalContext.current
    fun accessOn() = PermissionStatus.isNotificationListenerEnabled(context)
    var on by remember { mutableStateOf(prefs.nowPlayingEnabled && accessOn()) }
    var asked by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (asked && accessOn()) {
            prefs.nowPlayingEnabled = true
            on = true
        }
        asked = false
    }
    SwitchRow("Now playing", on) { turnOn ->
        if (turnOn && !accessOn()) {
            asked = true
            onEnable(
                PermissionStatus.Capability.NOTIFICATION_LISTENER,
                "Now playing reads the song from your music app's notification.",
            )
        } else {
            prefs.nowPlayingEnabled = turnOn
            on = turnOn
        }
    }
}
