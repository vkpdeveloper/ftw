package com.vkpdeveloper.ftw.ai.answer

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.capture.Capture
import com.vkpdeveloper.ftw.ai.capture.CaptureSaver
import com.vkpdeveloper.ftw.ai.screen.ScreenFinds
import com.vkpdeveloper.ftw.ai.text.SelectedTextActivity
import com.vkpdeveloper.ftw.ui.compose.screens.settings.PillButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A fresh clip with the one thing to do with it (N43). */
class ClipAction(val text: String, val verb: String, val run: suspend (Context) -> Unit)

/**
 * The clipboard row on top of an empty search: a clip copied in the last two
 * minutes and one verb that fits. The phone's text classifier picks Call, Map,
 * Email or Open; short text becomes a task; long text gets a summary.
 * Clips marked sensitive (passwords, codes) never show here.
 */
object ClipActions {
    const val FRESH_MS = 2 * 60_000L
    private const val TASK_MAX = 120
    private const val MAX_TEXT = 10_000
    private const val IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /**
     * The system clip, read while the drawer has focus (Android 10+ allows no
     * other time), aged by its own copy time so an old clip never looks new.
     */
    fun fresh(context: Context, now: () -> Long = System::currentTimeMillis): Flow<ClipAction?> = callbackFlow {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: run {
            close()
            return@callbackFlow
        }
        fun read() {
            trySend(current(clipboard, context, now()))
        }
        val listener = ClipboardManager.OnPrimaryClipChangedListener(::read)
        read()
        clipboard.addPrimaryClipChangedListener(listener)
        awaitClose { clipboard.removePrimaryClipChangedListener(listener) }
    }
        .distinctUntilChanged()
        .map { text -> text?.let { action(context, it) } }
        .flowOn(Dispatchers.Default)

    private fun current(clipboard: ClipboardManager, context: Context, now: Long): String? {
        // Before Android 8 a clip has no copy time, so freshness can't be told.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val description = clipboard.primaryClipDescription ?: return null
        if (description.extras?.getBoolean(IS_SENSITIVE, false) == true) return null
        if (now - description.timestamp !in 0 until FRESH_MS) return null
        val clip = runCatching { clipboard.primaryClip }.getOrNull()?.takeIf { it.itemCount > 0 } ?: return null
        return clip.getItemAt(0).coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT }
    }

    fun action(context: Context, clip: String): ClipAction {
        val text = clip.trim()
        val find = ScreenFinds.find(context, text).firstOrNull { covers(it.text, text) }
        if (find != null) return ClipAction(text, find.action) { find.open(it) }
        // A copied number with no country code is one the classifier can't place.
        if (isNumber(text)) return ClipAction(text, "Call") { ctx ->
            ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", text, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return when (fallback(text)) {
            Fallback.TASK -> ClipAction(text, "Add task") { CaptureSaver(it).save(Capture.Task(text)) }
            Fallback.SUMMARISE -> ClipAction(text, "Summarise") { ctx ->
                ctx.startActivity(
                    Intent(Intent.ACTION_PROCESS_TEXT)
                        .setComponent(ComponentName(ctx, SelectedTextActivity::class.java))
                        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    enum class Fallback { TASK, SUMMARISE }

    internal fun fallback(text: String) =
        if (text.length <= TASK_MAX && '\n' !in text) Fallback.TASK else Fallback.SUMMARISE

    /** Only digits and dial punctuation, long enough to be a phone and short enough to be one. */
    internal fun isNumber(text: String) =
        text.all { it.isDigit() || it in "+-() " } && text.count(Char::isDigit) in 8..15

    /** The find is the clip itself, not one number inside a paragraph. */
    internal fun covers(found: String, clip: String) =
        found.filter(Char::isLetterOrDigit).length * 10 >= clip.filter(Char::isLetterOrDigit).length * 6
}

@Composable
fun ClipRow(action: ClipAction, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        FtwText(text = "Copied", style = FtwTheme.typography.textSmall, alpha = 0.5f)
        FtwText(
            text = action.text.replace('\n', ' '),
            style = FtwTheme.typography.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        PillButton(action.verb) {
            scope.launch {
                runCatching { action.run(context) }
                    .onSuccess { onDone() }
                    .onFailure { FtwToast.show(context, ToastMessage(it.message ?: "Couldn't do that")) }
            }
        }
    }
}
