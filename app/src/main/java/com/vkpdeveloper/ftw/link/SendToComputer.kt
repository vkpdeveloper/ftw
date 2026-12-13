package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.PendingIntent
import android.content.ClipData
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
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import com.vkpdeveloper.ftw.clipboard.ClipImages
import com.vkpdeveloper.ftw.clipboard.ClipboardHistory
import com.vkpdeveloper.ftw.clipboard.ClipboardWatcher
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phone to computer, the ways Android allows: the share sheet ("Send to
 * computer": text, links and files), and the quick settings tile or the
 * connection notification's "Send clipboard", which open
 * this see-through screen for a moment because only the focused app may read
 * the clipboard. A copied image goes as an image, ready to paste. The
 * notification's "Send screenshot" comes here too, to ask for photo access
 * when ftw does not have it yet.
 */
class SendToComputerActivity : Activity() {
    private var clipPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.action) {
            // Read once the window has focus; before that Android hands back nothing.
            ACTION_CLIPBOARD -> clipPending = true
            ACTION_SCREENSHOT -> sendScreenshot()
            else -> {
                handleShare(intent)
                finish()
            }
        }
    }

    private fun sendScreenshot() {
        if (PermissionStatus.isPhotosGranted(this)) return sendLatestScreenshot()
        requestPermissions(PermissionStatus.runtimePermissions(Capability.PHOTOS), PHOTOS_REQUEST)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PHOTOS_REQUEST) return
        if (PermissionStatus.isPhotosGranted(this)) return sendLatestScreenshot()
        say("Allow photos to send screenshots")
        finish()
    }

    private fun sendLatestScreenshot() {
        val app = applicationContext
        Link.scope.launch {
            val count = LinkScreenshots.sendLatest(app)
            withContext(Dispatchers.Main) {
                when {
                    count == null -> say("No screenshot found")
                    count == 0 && Link.hasReady -> say("Update CalmOS on your computer to send images")
                    else -> sent(count)
                }
            }
        }
        finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !clipPending) return
        clipPending = false
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val image = clip?.let { ClipImages.imageUri(it) }
        if (clip != null && image != null) {
            sendImage(clip, image)
            finish()
            return
        }
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        when {
            text.isEmpty() -> say("Nothing copied")
            else -> sent(LinkClipboard.send(text))
        }
        finish()
    }

    /**
     * Read and converted off the main thread; the read grant lasts while the
     * clip stays on the clipboard. Kept in history like any copy, unless the
     * clip is marked sensitive.
     */
    private fun sendImage(clip: ClipData, uri: Uri) {
        val app = applicationContext
        val sensitive = ClipboardWatcher.isSensitive(clip.description)
        Link.scope.launch {
            val prepared = ClipImages.prepare(app, uri)
            val count = when {
                prepared == null -> null
                sensitive -> LinkClipboard.sendImage(prepared.file).also { prepared.file.delete() }
                else -> {
                    ClipboardHistory.addImage(app, prepared)
                    LinkClipboard.sendImage(ClipImages.file(app, prepared.name)).also { ClipboardHistory.prune(app) }
                }
            }
            withContext(Dispatchers.Main) {
                when {
                    count == null -> say("Could not read that image")
                    count == 0 && Link.hasReady -> say("Update CalmOS on your computer to send images")
                    else -> sent(count)
                }
            }
        }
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
        if (count == 0 || names.isEmpty()) return notConnected()
        say("Sent to ${names.joinToString(" and ")}")
    }

    /**
     * Nothing went, so say what to do next. Open Computers shows where CalmOS
     * draws its own toast; elsewhere Android's toast carries the words alone.
     */
    private fun notConnected() {
        val app = applicationContext
        LinkPeers.ensureLoaded(app)
        val paired = Prefs(app).companionEnabled && LinkPeers.peers.value.isNotEmpty()
        val text = if (paired) "No computer connected. Open CalmOS on your computer" else "No computer paired. Pair one in Settings > Computers"
        FtwToast.show(
            app,
            ToastMessage(text, action = "Open Computers", long = true, onAction = {
                runCatching { app.startActivity(AssistantHandoff.intent(app, AssistantHandoff.COMPUTERS_SETTINGS)) }
            }),
        )
    }

    private fun say(text: String) = FtwToast.show(applicationContext, ToastMessage(text))

    companion object {
        const val ACTION_CLIPBOARD = "com.vkpdeveloper.ftw.link.SEND_CLIPBOARD"
        const val ACTION_SCREENSHOT = "com.vkpdeveloper.ftw.link.SEND_SCREENSHOT"
        private const val PHOTOS_REQUEST = 1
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
