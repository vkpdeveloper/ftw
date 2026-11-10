package com.vkpdeveloper.ftw.clipboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Listens for primary-clip changes while the launcher process holds focus and
 * mirrors them into [ClipboardDatabase].
 *
 * Android 10+ restricts clipboard reads to the foreground app, IME, or default
 * launcher — so capture is best-effort. We also poll on [captureNow] which the
 * drawer calls when it opens, to scoop up clips copied just before the user
 * returned to the launcher.
 */
object ClipboardWatcher {

    private const val TAG = "ClipboardWatcher"
    private const val MAX_ENTRIES = 100
    private val EXPIRY_MS = TimeUnit.DAYS.toMillis(7)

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
                val clip = cm.primaryClip ?: return@launch
                if (clip.itemCount == 0) return@launch
                val text = clip.getItemAt(0).coerceToText(context)?.toString()?.trim().orEmpty()
                if (text.isBlank() || text.length > 10_000) return@launch

                val dao = ClipboardDatabase.getInstance(context).clipboardDao()
                if (dao.latestText() == text) return@launch
                dao.insert(ClipboardEntry(text = text, timestamp = System.currentTimeMillis()))
                // Copied while ftw had focus: connected computers get it too.
                com.vkpdeveloper.ftw.link.LinkClipboard.onLocalCopy(text)
                dao.pruneOlderThan(System.currentTimeMillis() - EXPIRY_MS)
                dao.pruneToCap(MAX_ENTRIES)
            } catch (e: Exception) {
                Log.w(TAG, "Clipboard capture failed", e)
            }
        }
    }

    // Read on every version: the system only acts on it from 13, but FTW's own
    // codes set it everywhere so they never land in history.
    private fun isSensitive(description: ClipDescription): Boolean =
        description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
}
