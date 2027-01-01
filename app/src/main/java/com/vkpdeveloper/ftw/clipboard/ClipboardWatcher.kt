package com.vkpdeveloper.ftw.clipboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.vkpdeveloper.ftw.link.LinkClipboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Listens for primary-clip changes while the launcher process holds focus and
 * mirrors them into [ClipboardDatabase]: text, and images through [ClipImages].
 *
 * Android 10+ restricts clipboard reads to the foreground app, IME, or default
 * launcher — so capture is best-effort. We also poll on [captureNow] which the
 * drawer calls when it opens, to scoop up clips copied just before the user
 * returned to the launcher.
 */
object ClipboardWatcher {

    private const val TAG = "ClipboardWatcher"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null

    fun start(context: Context) {
        if (listener != null) return
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val handler = ClipboardManager.OnPrimaryClipChangedListener { capture(appCtx, cm) }
        runCatching { cm.addPrimaryClipChangedListener(handler) }
            .onSuccess { listener = handler }
            .onFailure { Log.w(TAG, "Failed to register clipboard listener", it) }
    }

    /** Read the current primary clip and insert if new. Safe to call repeatedly. */
    fun captureNow(context: Context) {
        val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        capture(context.applicationContext, cm)
    }

    private fun capture(context: Context, cm: ClipboardManager) {
        scope.launch {
            try {
                val description = cm.primaryClipDescription ?: return@launch
                if (isSensitive(description)) return@launch
                if (ClipboardHistory.isSaved(copiedAt(description))) return@launch
                val clip = cm.primaryClip ?: return@launch
                if (clip.itemCount == 0) return@launch
                val image = ClipImages.imageUri(clip)
                if (image != null) {
                    captureImage(context, image, copiedAt(clip.description))
                    return@launch
                }
                val text = clip.getItemAt(0).coerceToText(context)?.toString()?.trim().orEmpty()
                if (text.isBlank() || text.length > 10_000) return@launch

                val dao = ClipboardDatabase.getInstance(context).clipboardDao()
                val latest = dao.latest()
                if (latest?.image == null && latest?.text == text) return@launch
                dao.insert(ClipboardEntry(text = text, timestamp = System.currentTimeMillis()))
                // Copied while ftw had focus: connected computers get it too.
                LinkClipboard.onLocalCopy(text)
                ClipboardHistory.prune(context)
            } catch (e: Exception) {
                Log.w(TAG, "Clipboard capture failed", e)
            }
        }
    }

    private suspend fun captureImage(context: Context, uri: Uri, clipTime: Long) {
        val prepared = ClipImages.prepare(context, uri) ?: return
        val name = ClipboardHistory.addImage(context, prepared, clipTime) ?: return
        LinkClipboard.onLocalImage(context, name)
        ClipboardHistory.prune(context)
    }

    private fun copiedAt(description: ClipDescription): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) description.timestamp else 0L

    // Read on every version: the system only acts on it from 13, but FTW's own
    // codes set it everywhere so they never land in history.
    internal fun isSensitive(description: ClipDescription): Boolean =
        description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
}
