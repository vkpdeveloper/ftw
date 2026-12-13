package com.vkpdeveloper.ftw.homeline

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.helper.openCalendar
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.RemoteActivity
import com.vkpdeveloper.ftw.nowplaying.NOW_PLAYING_HEIGHT
import com.vkpdeveloper.ftw.nowplaying.NowPlayingLine
import com.vkpdeveloper.ftw.nowplaying.NowPlayingSession
import com.vkpdeveloper.ftw.nowplaying.sendFromHome
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SwitchRow
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/** What home's line shows, in page order, and the minute it was worked out for. */
data class HomeLineState(val lines: List<HomeLine>, val now: Long)

/**
 * Every line home could show right now. Reads the calendar only while home is
 * started, every few minutes and again when the shown event drops out; the
 * clock ticks each minute only while an event's "in 40 min" needs it. Live
 * notifications and music push their own changes. Settings and "Not now" are
 * followed live from Prefs.
 *
 * A State, read by the pager, so a tick or a new song recomposes the line and
 * not the screen that holds it.
 */
@Composable
fun rememberHomeLines(music: State<NowPlayingSession?>): State<HomeLineState> {
    val context = LocalContext.current
    val prefs = remember(context) { Prefs(context) }
    var kindsOn by remember { mutableStateOf(prefs.lineKindsOn) }
    var hidden by remember { mutableStateOf(NotNow.decode(prefs.homeLineNotNow)) }
    DisposableEffect(prefs) {
        // Same file Prefs wraps. Held here so the weakly kept listener lives.
        val file = context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            kindsOn = prefs.lineKindsOn
            hidden = NotNow.decode(prefs.homeLineNotNow)
        }
        file.registerOnSharedPreferenceChangeListener(listener)
        onDispose { file.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val live = LiveLines.lines.collectAsStateWithLifecycle()
    var event by remember { mutableStateOf<EventLine?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            now = System.currentTimeMillis()
            launch {
                snapshotFlow { HomeLineKind.EVENT in kindsOn }.collectLatest { eventsOn ->
                    if (!eventsOn) {
                        event = null
                        return@collectLatest
                    }
                    while (true) {
                        val at = System.currentTimeMillis()
                        val next = withContext(Dispatchers.IO) { NextEvent.query(context, at) }
                        event = next
                        delay(NextEvent.requeryIn(next, at))
                    }
                }
            }
            // Only an event's line reads the time, so only then does the clock tick.
            snapshotFlow { event != null }.collectLatest { hasEvent ->
                while (hasEvent) {
                    now = System.currentTimeMillis()
                    delay(MINUTE_MS - now % MINUTE_MS)
                }
            }
        }
    }

    return remember {
        derivedStateOf {
            val time = now
            // A kept event leaves on time even between calendar reads.
            val shownEvent = event?.takeIf { NextEvent.stillShown(it, time) }
            val all = listOfNotNull<HomeLine>(music.value?.let(::MusicLine), shownEvent) + live.value.values
            HomeLineState(HomeLines.arrange(all, kindsOn, hidden, time), time)
        }
    }
}

private const val MINUTE_MS = 60_000L

/**
 * Home's one line above the dock. With more than one, it pages sideways under
 * the finger. Sideways drags on the line never leave it: home only switches
 * profiles from swipes that start above the line. A tap does the obvious thing; a long-press asks
 * [onMenu] for the line's actions.
 */
@Composable
fun HomeLinePager(
    lines: State<HomeLineState>,
    visible: Boolean,
    onOpenApp: (packageName: String) -> Unit,
    onMenu: (HomeLine) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = lines.value
    // Kept so the line can fade out with its words still on it.
    var last by remember { mutableStateOf(state) }
    if (state.lines.isNotEmpty()) last = state
    AnimatedVisibility(
        visible = visible && state.lines.isNotEmpty(),
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val shown = last
        val context = LocalContext.current
        val pager = rememberPagerState { shown.lines.size }
        // Pages keep their place by key, so a new most-urgent line would land
        // off screen. Bring the first page back whenever it changes.
        val topId = shown.lines.firstOrNull()?.id
        LaunchedEffect(topId) {
            if (pager.currentPage != 0) pager.animateScrollToPage(0)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(NOW_PLAYING_HEIGHT)
                // A sideways drag on the line is the line's, even with one page and
                // the pager off: taking it stops the tap from opening the app.
                .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> change.consume() } },
        ) {
            HorizontalPager(
                state = pager,
                key = { shown.lines.getOrNull(it)?.id ?: it },
                userScrollEnabled = shown.lines.size > 1,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val line = shown.lines.getOrNull(page) ?: return@HorizontalPager
                val menu = {
                    context.hapticTick()
                    onMenu(line)
                }
                if (line is MusicLine) {
                    NowPlayingLine(session = line.session, visible = true, onOpenApp = onOpenApp, onLongPress = menu)
                } else {
                    WordsLine(line, shown.now, onClick = { open(context, line, onOpenApp) }, onLongClick = menu)
                }
            }
            if (shown.lines.size > 1) {
                PageDots(
                    count = shown.lines.size,
                    current = pager.currentPage,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WordsLine(line: HomeLine, now: Long, onClick: () -> Unit, onLongClick: () -> Unit) {
    val context = LocalContext.current
    val (lead, tail) = words(context, line, now)
    val base = FtwTheme.typography.textSmall
    val ink = FtwTheme.colors.primary
    val text = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(lead) }
        if (tail.isNotBlank()) {
            withStyle(SpanStyle(color = ink.copy(alpha = ink.alpha * 0.55f))) {
                append("  ")
                append(tail)
            }
        }
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = base.copy(fontSize = base.fontSize * 0.9f, color = ink),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(CircleShape)
                .combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/** Bold lead and dim tail: "Dentist  in 40 min", "Your order  Out for delivery". */
private fun words(context: Context, line: HomeLine, now: Long): Pair<String, String> = when (line) {
    is EventLine -> line.title to NextEvent.whenText(context, line.begin, now)
    is LiveLine -> line.title to listOfNotNull(line.status.ifBlank { null }, line.percent?.let { "$it%" }).joinToString("  ·  ")
    is MusicLine -> (line.session.track?.title.orEmpty()) to (line.session.track?.artist.orEmpty())
}

@Composable
private fun PageDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    val ink = FtwTheme.colors.primary
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(count) {
            Box(Modifier.size(4.dp).clip(CircleShape).background(ink.copy(alpha = if (it == current) 0.7f else 0.22f)))
        }
    }
}

private fun open(context: Context, line: HomeLine, onOpenApp: (String) -> Unit) {
    when (line) {
        is EventLine -> runCatching { context.startActivity(NextEvent.openIntent(line)) }.onFailure { openCalendar(context) }
        is LiveLine -> openLive(context, line, onOpenApp)
        is MusicLine -> Unit
    }
}

/** Opens the notification where it points, unless Paused apps or deep mode should have a say. */
private fun openLive(context: Context, line: LiveLine, onOpenApp: (String) -> Unit) {
    val pkg = line.packageName
    val gated = !PausedAppsStore(context).isAllowed(pkg) ||
        (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(pkg))
    val target = line.contentIntent
    if (gated || target == null || !target.sendFromHome()) onOpenApp(pkg)
}

class LineAction(val label: String, val run: () -> Unit)

/** The long-press menu: what this kind of line can do, then "Not now" and "Never show this kind". */
fun lineActions(
    context: Context,
    prefs: Prefs,
    line: HomeLine,
    onOpenApp: (String) -> Unit,
    onEnable: EnableCapability,
): List<LineAction> {
    val own = when (line) {
        is EventLine -> listOfNotNull(
            LineAction("Remind me in 10 min") {
                val at = EventReminder.schedule(context, line)
                if (!PermissionStatus.isGranted(context, prefs, Capability.POST_NOTIFICATIONS)) {
                    onEnable(Capability.POST_NOTIFICATIONS, "So the reminder can show up.")
                }
                context.showToast("Reminder at ${DateFormat.getTimeFormat(context).format(Date(at))}")
            },
            if (line.location.isBlank()) null else LineAction("Directions") {
                runCatching { context.startActivity(NextEvent.directionsIntent(line)) }
            },
        )
        is LiveLine -> listOf(
            if (line.kind == HomeLineKind.ORDER) {
                LineAction("Open ${line.appLabel}") { onOpenApp(line.packageName) }
            } else {
                LineAction("Open") { openLive(context, line, onOpenApp) }
            },
        )
        // The computer's own media is a tap away while one is connected.
        is MusicLine -> if (Link.hasReady) listOf(LineAction("Remote") { RemoteActivity.open(context) }) else emptyList()
    }
    return own + listOf(
        LineAction("Not now") { NotNow.hide(prefs, line) },
        LineAction("Never show this kind") { prefs.setLineKindOn(line.kind, false) },
    )
}

/**
 * The long-press menu, a rounded card floating [bottom] above the screen's
 * foot. Drawn in home's own window rather than a Popup, so a touch anywhere
 * else closes it and goes nowhere.
 */
@Composable
fun HomeLineMenu(actions: List<LineAction>?, bottom: Dp, onDismiss: () -> Unit) {
    var last by remember { mutableStateOf(actions) }
    if (actions != null) last = actions
    AnimatedVisibility(visible = actions != null, enter = fadeIn(tween(140)), exit = fadeOut(tween(120))) {
        val rows = last ?: return@AnimatedVisibility
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(onDismiss) {
                    // Swallow the whole touch, so home neither taps nor swipes, then close.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        onDismiss()
                    }
                },
        ) {
            val hairline = FtwTheme.colors.primary.copy(alpha = 0.08f)
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottom)
                    .fillMaxWidth(0.74f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(dockSurface().compositeOver(Color.Black)),
            ) {
                rows.forEachIndexed { index, action ->
                    if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(hairline))
                    FtwText(
                        text = action.label,
                        style = FtwTheme.typography.textSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                onDismiss()
                                action.run()
                            }
                            .padding(horizontal = 22.dp, vertical = 18.dp),
                    )
                }
            }
        }
    }
}

/**
 * A Settings switch for one kind of line. Turning it on without the access it
 * reads from goes to the grant first; it turns on once access is there.
 */
@Composable
fun LineKindRow(kind: HomeLineKind, prefs: Prefs, onEnable: EnableCapability) {
    val context = LocalContext.current
    val (title, capability, why) = when (kind) {
        HomeLineKind.MUSIC -> Triple("Now playing", Capability.NOTIFICATION_LISTENER, "Now playing reads the song from your music app's notification.")
        HomeLineKind.EVENT -> Triple("Next event", Capability.CALENDAR, "Next event reads your calendar to show what's coming up.")
        HomeLineKind.ORDER -> Triple("Orders and rides", Capability.NOTIFICATION_LISTENER, "Orders and rides come from your apps' live notifications.")
        HomeLineKind.LIVE -> Triple("Live updates", Capability.NOTIFICATION_LISTENER, "Live updates come from your apps' notifications.")
    }
    fun accessOn() = PermissionStatus.isGranted(context, prefs, capability)
    var on by remember { mutableStateOf(kind in prefs.lineKindsOn && accessOn()) }
    var asked by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (asked && accessOn()) prefs.setLineKindOn(kind, true)
        asked = false
        on = kind in prefs.lineKindsOn && accessOn()
    }
    SwitchRow(title, on) { turnOn ->
        if (turnOn && !accessOn()) {
            asked = true
            onEnable(capability, why)
        } else {
            prefs.setLineKindOn(kind, turnOn)
            on = turnOn
        }
    }
}
