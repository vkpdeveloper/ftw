package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage

/**
 * Phone to computer, the ways Android allows: the share sheet ("Send to
 * computer": text, links and files), and the quick settings tile or the
 * connection notification's "Send clipboard", which open
 * this see-through screen for a moment because only the focused app may read
 * the clipboard.
 */
class SendToComputerActivity : Activity() {
    private var clipPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == ACTION_CLIPBOARD) {
            // Read once the window has focus; before that Android hands back nothing.
            clipPending = true
            return
        }
        handleShare(intent)
        finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !clipPending) return
        clipPending = false
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        when {
            text.isEmpty() -> say("Nothing copied")
            else -> sent(LinkClipboard.send(text))
        }
        finish()
    }

    private fun handleShare(intent: Intent) {
        val streams = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (streams.isNotEmpty()) {
            sent(streams.map { LinkFiles.send(applicationContext, it) }.minOrNull() ?: 0)
            return
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return say("Nothing to send")
        val link = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text)
        sent(if (link) LinkClipboard.sendLink(text) else LinkClipboard.send(text))
    }

    private fun sent(count: Int) {
        val names = Link.readyConnections.map { it.peerName }.distinct()
        say(if (count == 0 || names.isEmpty()) "No computer connected" else "Sent to ${names.joinToString(" and ")}")
    }

    private fun say(text: String) = FtwToast.show(applicationContext, ToastMessage(text))

    companion object {
        const val ACTION_CLIPBOARD = "com.vkpdeveloper.ftw.link.SEND_CLIPBOARD"
    }
}

object ComputerTile {
    fun refresh(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching { TileService.requestListeningState(context, ComponentName(context, ComputerTileService::class.java)) }
    }
}

/** Quick settings tile: sends what is copied to the connected computer. */
@RequiresApi(Build.VERSION_CODES.N)
class ComputerTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = if (Link.hasReady) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val open = Intent(this, SendToComputerActivity::class.java)
            .setAction(SendToComputerActivity.ACTION_CLIPBOARD)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }
}
