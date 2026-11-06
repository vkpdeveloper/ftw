package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.notifications.ScamCheck
import com.vkpdeveloper.ftw.notifications.digest.NotificationActions
import com.vkpdeveloper.ftw.notifications.digest.NotificationDigest
import com.vkpdeveloper.ftw.notifications.digest.NotificationReply
import com.vkpdeveloper.ftw.notifications.history.HistoryNote
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.reminders.Reminder
import com.vkpdeveloper.ftw.reminders.ReminderPlace
import com.vkpdeveloper.ftw.reminders.Reminders
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.SimpleTextField
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * The digest while AI may read notifications and FTW has some kept, else
 * null so the view stays today's plain app list. [packages] are the apps
 * the view may show.
 */
@Composable
fun rememberNotificationDigest(packages: Set<String>, view: Any): NotificationDigest.Digest? {
    val context = LocalContext.current
    val live by NotificationHistory.live.collectAsStateWithLifecycle()
    val dismissed by NotificationDigest.dismissed.collectAsStateWithLifecycle()
    val on = rememberDigestOn(live, view)
    var digest by remember { mutableStateOf<NotificationDigest.Digest?>(null) }
    LaunchedEffect(on, live, dismissed, packages) {
        val showing = live.values.filter { it.pkg in packages }
        if (!on || showing.isEmpty()) {
            digest = null
            return@LaunchedEffect
        }
        // A chat re-posts a few times as messages land; wait for it to settle.
        delay(250)
        digest = NotificationDigest.build(context, showing)
    }
    return digest
}

/**
 * AI on and history kept. Re-read on resume, on a new notification and on a
 * home view switch, since the setting can change in FTW's own Settings view.
 */
@Composable
private fun rememberDigestOn(live: Any, view: Any): Boolean {
    val context = LocalContext.current
    remember { NotificationDigest.restore(context) }
    var resumed by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }
    return remember(live, view, resumed) { AiGate.isOn(context) && NotificationHistory.isRecording(context) }
}

/**
 * Notifications with AI on: Needs you first (N32), then each app with what it
 * is showing, behind "Can wait" when there is something that needs the user.
 * Tapping a message that needs the user opens a reply (N34); holding any
 * line offers Reply, Catch me up (N37), Make a task (N40) and Later (N38).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotificationDigestView(
    digest: NotificationDigest.Digest,
    apps: List<AppModel>,
    topInset: Dp,
    bottomInset: Dp,
    onOpenApp: (AppModel) -> Unit,
    onAppLongPress: (AppModel) -> Unit,
    onMakeTask: (String) -> Unit,
) {
    val context = LocalContext.current
    val live by NotificationHistory.live.collectAsStateWithLifecycle()
    var showRest by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<NotificationHistory.Live?>(null) }
    var replying by remember { mutableStateOf<NotificationHistory.Live?>(null) }
    val muted = FtwTheme.colors.primary.copy(alpha = 0.5f)
    val needsKeys = digest.needsYou.map { it.key }.toSet()
    val restOpen = showRest || digest.needsYou.isEmpty()
    val tap = { item: NotificationHistory.Live ->
        if (item.isMessage && item.key in needsKeys && NotificationReply.canReply(item)) replying = item
        else if (!NotificationReply.open(item)) openApp(context, item.pkg)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (digest.needsYou.isNotEmpty()) {
            item(key = "needs") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FtwText("Needs you", style = FtwTheme.typography.textSmallBold, modifier = Modifier.weight(1f))
                    if (digest.needsYou.any { it.summarized }) {
                        FtwText("Summary", style = FtwTheme.typography.textSmall, color = muted)
                    }
                }
            }
            items(digest.needsYou, key = { "need:${it.key}" }) { line ->
                Column(
                    Modifier.fillMaxWidth().combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { live[line.key]?.let(tap) },
                        onLongClick = { held = live[line.key] },
                    ),
                ) {
                    FtwText(line.text, style = FtwTheme.typography.textMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FtwText(
                        "${NotificationDigest.appLabel(context, line.pkg)} · ${ago(line.postedAt)}",
                        style = FtwTheme.typography.textSmall,
                        color = muted,
                        maxLines = 1,
                    )
                }
            }
            if (digest.canWait > 0) {
                item(key = "canwait") {
                    FtwText(
                        "Can wait: ${digest.canWait} from ${digest.canWaitApps} ${if (digest.canWaitApps == 1) "app" else "apps"}",
                        style = FtwTheme.typography.textSmall,
                        color = muted,
                        modifier = Modifier.padding(top = 4.dp).combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { showRest = !showRest },
                        ),
                    )
                }
            }
        }
        if (restOpen) {
            apps.forEach { app ->
                val lines = live.values
                    .filter { it.pkg == app.appPackage && it.key !in needsKeys && !NotificationDigest.isDismissed(it) }
                    .sortedByDescending { it.postedAt }
                item(key = "app:${app.appPackage}|${app.user}") {
                    Row(
                        modifier = Modifier.padding(top = 8.dp).combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onOpenApp(app) },
                            onLongClick = { onAppLongPress(app) },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FtwText(app.appLabel, style = FtwTheme.typography.appName, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (lines.isNotEmpty()) {
                            Spacer(Modifier.width(10.dp))
                            FtwText("${lines.size}", style = FtwTheme.typography.textSmall, color = muted)
                        }
                    }
                }
                items(lines, key = { "line:${it.key}" }) { item ->
                    Column(
                        Modifier.fillMaxWidth().combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { tap(item) },
                            onLongClick = { held = item },
                        ),
                    ) {
                        FtwText(item.conversation.ifBlank { app.appLabel }, style = FtwTheme.typography.textSmallBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sender = if (item.isGroup && item.lastSender.isNotBlank()) "${item.lastSender}: " else ""
                        FtwText("$sender${item.lastText}", style = FtwTheme.typography.textSmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        ScamCheck.line(item.lastSender.ifBlank { item.conversation }, item.lastText)?.let {
                            FtwText(it, style = FtwTheme.typography.textSmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }

    held?.let { item ->
        NotificationLineSheet(
            item = item,
            onDismiss = { held = null },
            onReply = { held = null; replying = item },
            onMakeTask = { draft -> held = null; onMakeTask(draft) },
        )
    }
    replying?.let { item -> ReplySheet(item = item, onDismiss = { replying = null }) }
}

private enum class LineStep { ACTIONS, CATCH_UP, LATER }

/** Holding a notification line: what it can turn into. */
@Composable
fun NotificationLineSheet(
    item: NotificationHistory.Live,
    onDismiss: () -> Unit,
    onReply: (() -> Unit)?,
    onMakeTask: ((String) -> Unit)?,
    laterOnly: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(if (laterOnly) LineStep.LATER else LineStep.ACTIONS) }
    var catchUp by remember { mutableStateOf<NotificationActions.CatchUp?>(null) }
    var caughtUp by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    val app = NotificationDigest.appLabel(context, item.pkg)
    val title = item.conversation.ifBlank { item.lastSender }.ifBlank { app }
    FtwSheet(onDismiss = onDismiss, title = title) {
        when (step) {
            LineStep.ACTIONS -> {
                SheetText("$app · ${ago(item.postedAt)}")
                if (item.isGroup) {
                    SheetAction("Catch me up", onClick = {
                        step = LineStep.CATCH_UP
                        scope.launch { catchUp = NotificationActions.catchUp(context, item); caughtUp = true }
                    })
                }
                if (onReply != null && item.isMessage && NotificationReply.canReply(item)) SheetAction("Reply", onClick = onReply)
                if (onMakeTask != null) {
                    SheetAction(if (working) "Making a task…" else "Make a task", onClick = {
                        if (working) return@SheetAction
                        working = true
                        scope.launch { onMakeTask(NotificationActions.taskFrom(context, item)) }
                    })
                    SheetAction("Add to calendar", onClick = {
                        onDismiss()
                        addToCalendar(context, title, item.lastText)
                    })
                }
                SheetAction("Remind me later", onClick = { step = LineStep.LATER })
                SheetAction("Open ${if (item.isMessage) "chat" else app}", onClick = {
                    onDismiss()
                    if (!NotificationReply.open(item)) openApp(context, item.pkg)
                })
            }
            LineStep.CATCH_UP -> {
                val summary = catchUp
                when {
                    summary != null -> {
                        summary.lines.forEach { FtwText(it, style = FtwTheme.typography.textSmall, modifier = Modifier.padding(horizontal = 4.dp)) }
                        SheetText("Based on ${summary.seen} ${if (summary.seen == 1) "message" else "messages"} FTW saw", Modifier.padding(top = 8.dp))
                    }
                    caughtUp -> SheetText("FTW has nothing kept from this chat, or AI isn't available right now.")
                    else -> SheetText("Reading the chat…")
                }
                SheetAction("Open chat", onClick = {
                    onDismiss()
                    if (!NotificationReply.open(item)) openApp(context, item.pkg)
                })
            }
            LineStep.LATER -> LaterChoices(item, title, onDone = onDismiss)
        }
    }
}

/** Later by time or by place (N38). Times are "around": FTW never uses exact alarms. */
@Composable
private fun LaterChoices(item: NotificationHistory.Live, title: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val places = remember { Reminders.places(context) }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val now = remember { System.currentTimeMillis() }
    val app = NotificationDigest.appLabel(context, item.pkg)
    SheetText("$app: ${item.lastText.lines().first().take(80)}")
    CapabilityEnabler(prefs) { enable ->
        fun set(at: Long?, place: ReminderPlace?, said: String) {
            if (!PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.POST_NOTIFICATIONS)) {
                enable(PermissionStatus.Capability.POST_NOTIFICATIONS, "To bring this back later, ftw needs to post a notification.")
                return
            }
            val reminder = Reminders.add(
                context,
                Reminder(title = "$app: $title", detail = item.lastText.take(300), pkg = item.pkg, at = at, place = place),
            )
            NotificationDigest.dismiss(context, item)
            onDone()
            FtwToast.show(context, ToastMessage("I'll remind you $said", action = "Undo", onAction = { Reminders.remove(context, reminder.id) }))
        }
        val hour = now + 60 * 60 * 1000L
        val tonight = Reminders.tonight(now)
        val morning = Reminders.tomorrowMorning(now)
        LaterRow("In 1 hour", time.format(Date(hour))) { set(hour, null, "around ${time.format(Date(hour))}") }
        if (tonight - now < 20 * 60 * 60 * 1000L && tonight - now > 60 * 60 * 1000L) {
            LaterRow("Tonight", "around ${time.format(Date(tonight))}") { set(tonight, null, "tonight") }
        }
        LaterRow("Tomorrow morning", "around ${time.format(Date(morning))}") { set(morning, null, "tomorrow morning") }
        places.firstOrNull { it.label.equals("home", true) }?.let { home ->
            LaterRow("When I get home", null) { set(null, ReminderPlace(home.lat, home.lng, home.radius, home.label, false), "when you get home") }
        }
        places.firstOrNull { it.label.lowercase() in setOf("work", "office") }?.let { work ->
            LaterRow("When I leave ${work.label.lowercase()}", null) {
                set(null, ReminderPlace(work.lat, work.lng, work.radius, work.label, true), "when you leave ${work.label.lowercase()}")
            }
        }
    }
}

@Composable
private fun LaterRow(label: String, value: String?, onClick: () -> Unit) {
    SheetAction(if (value == null) label else "$label  ·  $value", onClick = onClick)
}

@Composable
private fun ReplySheet(item: NotificationHistory.Live, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val who = item.conversation.ifBlank { item.lastSender }.ifBlank { NotificationDigest.appLabel(context, item.pkg) }
    var messages by remember { mutableStateOf<List<HistoryNote>>(emptyList()) }
    var drafts by remember { mutableStateOf<List<String>>(emptyList()) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(item.key) {
        messages = NotificationReply.recent(context, item)
        drafts = NotificationReply.drafts(context, item, messages)
    }
    FtwSheet(onDismiss = onDismiss, title = who) {
        SheetText("${NotificationDigest.appLabel(context, item.pkg)} · ${ago(item.postedAt)}")
        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val shown = messages.ifEmpty { null }?.map { it.text } ?: listOf(item.lastText)
            shown.forEach { FtwText(it, style = FtwTheme.typography.textSmall) }
        }
        if (drafts.isNotEmpty()) {
            FtwText(
                "Drafts",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primary.copy(alpha = 0.5f),
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
            drafts.forEach { draft -> SheetAction(draft, onClick = { text = draft }) }
        }
        SimpleTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = "Write a reply",
            singleLine = false,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        SolidButton("Send to $who", enabled = text.isNotBlank()) {
            scope.launch {
                val sent = NotificationReply.send(context, item, text.trim())
                onDismiss()
                FtwToast.show(
                    context,
                    if (sent) ToastMessage("Sent to ", bold = who, action = "Open chat", onAction = { NotificationReply.open(item) })
                    else ToastMessage("Couldn't send from here", action = "Open chat", onAction = { NotificationReply.open(item) }),
                )
            }
        }
    }
}

/**
 * The person waiting on the user longest (N33), for the home line. Rules only,
 * so it costs nothing while home is showing.
 */
@Composable
fun rememberWaitingOnYou(packages: Set<String>, view: Any): List<NotificationHistory.Live> {
    val live by NotificationHistory.live.collectAsStateWithLifecycle()
    val dismissed by NotificationDigest.dismissed.collectAsStateWithLifecycle()
    val on = rememberDigestOn(live, view)
    var tick by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    return remember(on, live, dismissed, packages, tick) {
        if (!on) emptyList()
        else NotificationActions.waiting(live.values.filter { it.pkg in packages }, { NotificationDigest.isDismissed(it, dismissed) })
    }
}

/** "Priya asked about Friday · 3 h ago  +1" in the one line above the dock. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WaitingLine(waiting: List<NotificationHistory.Live>, visible: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var last by remember { mutableStateOf(waiting.firstOrNull()) }
    waiting.firstOrNull()?.let { last = it }
    var held by remember { mutableStateOf<NotificationHistory.Live?>(null) }
    var later by remember { mutableStateOf<NotificationHistory.Live?>(null) }
    val muted = FtwTheme.colors.primary.copy(alpha = 0.5f)
    AnimatedVisibility(
        visible = visible && waiting.isNotEmpty(),
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val item = last ?: return@AnimatedVisibility
        val who = item.conversation.ifBlank { item.lastSender }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(WAITING_LINE_HEIGHT)
                .padding(horizontal = 20.dp)
                .clip(CircleShape)
                .combinedClickable(
                    onClickLabel = "Open chat",
                    onClick = { NotificationReply.open(item) },
                    onLongClick = { held = item },
                )
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                "$who: ${item.lastText.lines().first()}",
                style = FtwTheme.typography.textSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(10.dp))
            FtwText(ago(item.postedAt), style = FtwTheme.typography.textSmall, color = muted, maxLines = 1)
            if (waiting.size > 1) {
                Spacer(Modifier.width(10.dp))
                FtwText("+${waiting.size - 1}", style = FtwTheme.typography.textSmall, color = muted, maxLines = 1)
            }
            Spacer(Modifier.fillMaxHeight())
        }
    }
    held?.let { item ->
        FtwSheet(onDismiss = { held = null }, title = item.conversation.ifBlank { item.lastSender }) {
            SheetAction("Done", onClick = { NotificationDigest.dismiss(context, item); held = null })
            SheetAction("Remind me tonight", onClick = { held = null; later = item })
            SheetAction("Not now", onClick = { NotificationDigest.dismiss(context, item); held = null })
        }
    }
    later?.let { item ->
        NotificationLineSheet(item, onDismiss = { later = null }, onReply = null, onMakeTask = null, laterOnly = true)
    }
}

val WAITING_LINE_HEIGHT = 48.dp

private fun addToCalendar(context: Context, title: String, text: String) {
    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, title)
        .putExtra(CalendarContract.Events.DESCRIPTION, text.take(500))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openApp(context: Context, pkg: String) {
    context.packageManager.getLaunchIntentForPackage(pkg)?.let { runCatching { context.startActivity(it) } }
}

/** "now", "12 min ago", "3 h ago", else days. */
internal fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - at) / 60_000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} d ago"
    }
}
