package com.vkpdeveloper.ftw.homeline

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.nowplaying.NOW_PLAYING_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeRequests
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val REFRESH_MS = 5 * 60_000L

/**
 * The line home should show, or null. Reads the sources when home starts,
 * when [key] changes (home view switches) and every few minutes while home is
 * on screen. Nothing runs while home is out of sight.
 */
@Composable
fun rememberHomeLine(key: Any?): Pair<HomeLineItem?, () -> Unit> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var item by remember { mutableStateOf<HomeLineItem?>(null) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycleOwner, key, version) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                item = withContext(Dispatchers.IO) { HomeLines.current(context) }
                delay(REFRESH_MS)
            }
        }
    }
    return item to { version++ }
}

/**
 * One quiet line above the dock, where Now playing sits. Tap does the one
 * thing; long-press offers Not now and Never show this kind.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeLineView(item: HomeLineItem?, visible: Boolean, onChanged: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var last by remember { mutableStateOf(item) }
    if (item != null) last = item
    var menu by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = visible && item != null,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val current = last ?: return@AnimatedVisibility
        val base = FtwTheme.typography.textSmall
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(NOW_PLAYING_HEIGHT)
                .padding(start = 20.dp, end = 22.dp)
                .clip(CircleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = "Open",
                    onLongClickLabel = "More",
                    onClick = { current.tap?.let { open(context, it) } },
                    onLongClick = { menu = true },
                )
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = current.text,
                style = base.copy(fontSize = base.fontSize * 0.9f, color = FtwTheme.colors.primary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (menu) {
        val current = last
        FtwSheet(onDismiss = { menu = false }) {
            if (current != null) {
                current.more.forEach { action ->
                    SheetAction(action.label, onClick = {
                        open(context, action.tap)
                        menu = false
                    })
                }
                SheetAction("Not now", onClick = {
                    HomeLines.notNow(context, current)
                    menu = false
                    onChanged()
                })
                SheetAction("Never show ${current.kind.label.lowercase()}", onClick = {
                    HomeLines.turnOff(context, current.kind)
                    menu = false
                    onChanged()
                })
            }
        }
    }
}

private fun open(context: Context, tap: HomeLineTap) {
    when (tap) {
        is HomeLineTap.Open -> HomeRequests.show(tap.target)
        is HomeLineTap.Uri -> runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(tap.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        is HomeLineTap.Report -> context.startActivity(
            com.vkpdeveloper.ftw.briefs.ReportActivity.intent(context, android.net.Uri.parse(tap.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        is HomeLineTap.Message -> com.vkpdeveloper.ftw.actions.AppIntents
            .message(com.vkpdeveloper.ftw.actions.AppIntents.MessageChannel.SMS, tap.number, tap.text)
            ?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        is HomeLineTap.App -> context.packageManager.getLaunchIntentForPackage(tap.packageName)?.let {
            runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
