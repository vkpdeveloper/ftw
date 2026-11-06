package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.notifications.digest.NotificationDigest
import com.vkpdeveloper.ftw.notifications.digest.NotificationReply
import com.vkpdeveloper.ftw.notifications.history.HistoryNote
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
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

/**
 * The digest while AI may read notifications, else null so the view stays
 * the plain app list. [packages] are the apps the view may show.
 */
@Composable
fun rememberNotificationDigest(packages: Set<String>): NotificationDigest.Digest? {
    val context = LocalContext.current
    val live by NotificationHistory.live.collectAsStateWithLifecycle()
    val dismissed by NotificationDigest.dismissed.collectAsStateWithLifecycle()
    var on by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        on = AiGate.isOn(context) && NotificationHistory.isRecording(context)
    }
    var digest by remember { mutableStateOf<NotificationDigest.Digest?>(null) }
    LaunchedEffect(on, live, dismissed, packages) {
        if (!on) {
            digest = null
            return@LaunchedEffect
        }
        // A chat re-posts a few times as messages land; wait for it to settle.
        delay(250)
        digest = NotificationDigest.build(context, live.values.filter { it.pkg in packages })
            .takeIf { it.needsYou.isNotEmpty() }
    }
    return digest
}

/**
 * Needs you lines at the top of Notifications (N32), with the normal app list
 * behind "Can wait". A message line opens a reply sheet (N34); anything else
 * opens the notification itself.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotificationDigestView(
    digest: NotificationDigest.Digest,
    topInset: Dp,
    appList: @Composable (topInset: Dp) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val live by NotificationHistory.live.collectAsStateWithLifecycle()
    var showRest by remember { mutableStateOf(false) }
    var headerHeight by remember { mutableIntStateOf(0) }
    var replying by remember { mutableStateOf<NotificationHistory.Live?>(null) }
    val muted = FtwTheme.colors.primary.copy(alpha = 0.5f)

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topInset, start = 24.dp, end = 24.dp)
                .onSizeChanged { headerHeight = it.height },
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FtwText("Needs you", style = FtwTheme.typography.textSmallBold, modifier = Modifier.weight(1f))
                if (digest.needsYou.any { it.summarized }) {
                    FtwText("Summary", style = FtwTheme.typography.textSmall, color = muted)
                }
            }
            digest.needsYou.forEach { line ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                val item = live[line.key] ?: return@combinedClickable
                                if (item.isMessage && NotificationReply.canReply(item)) replying = item
                                else if (!NotificationReply.open(item)) openApp(context, item.pkg)
                            },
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
                FtwText(
                    "Can wait: ${digest.canWait} from ${digest.canWaitApps} ${if (digest.canWaitApps == 1) "app" else "apps"}",
                    style = FtwTheme.typography.textSmall,
                    color = muted,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { showRest = !showRest },
                        ),
                )
            }
        }
        if (showRest && digest.canWait > 0) appList(topInset + with(density) { headerHeight.toDp() })
    }

    replying?.let { item ->
        ReplySheet(item = item, onDismiss = { replying = null })
    }
}

@Composable
private fun ReplySheet(item: NotificationHistory.Live, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val who = item.lastSender.ifBlank { item.conversation }.ifBlank { NotificationDigest.appLabel(context, item.pkg) }
    var messages by remember { mutableStateOf<List<HistoryNote>>(emptyList()) }
    var drafts by remember { mutableStateOf<List<String>>(emptyList()) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(item.key) {
        messages = NotificationReply.recent(context, item)
        drafts = NotificationReply.drafts(context, item, messages)
    }
    FtwSheet(onDismiss = onDismiss, title = if (item.isGroup) item.conversation else who) {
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

private fun openApp(context: android.content.Context, pkg: String) {
    context.packageManager.getLaunchIntentForPackage(pkg)?.let { runCatching { context.startActivity(it) } }
}

/** "now", "12 min ago", "3 h ago", else the day. */
internal fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - at) / 60_000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} d ago"
    }
}
