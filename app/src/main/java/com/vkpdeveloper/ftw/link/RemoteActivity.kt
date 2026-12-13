package com.vkpdeveloper.ftw.link

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.remote.RemoteModel
import com.vkpdeveloper.ftw.ui.compose.screens.remote.RemoteScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * The computer remote. Its own activity so that, while it is open and a
 * computer is connected, the phone's volume buttons go to the computer:
 * its volume in Media, previous and next slide in Slides.
 */
class RemoteActivity : AppCompatActivity() {

    private lateinit var model: RemoteModel

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale *= Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opened from a tile or the drawer, the launcher may not have set these yet.
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        FtwStyleController.init(prefs)
        model = ViewModelProvider(this)[RemoteModel::class.java]
        setContent {
            FtwTheme(darkTheme = true) {
                RemoteScreen(
                    model,
                    onBack = ::finish,
                    onOpenComputers = { openSettings(AssistantHandoff.COMPUTERS_SETTINGS) },
                    onPair = { openSettings(AssistantHandoff.PAIR_COMPUTER) },
                )
            }
        }
    }

    /** Leaves the remote for CalmOS's own Settings page that fixes what is missing. */
    private fun openSettings(handoff: AssistantHandoff) {
        runCatching { startActivity(AssistantHandoff.intent(this, handoff)) }
        finish()
    }

    override fun onStart() {
        super.onStart()
        model.start()
    }

    override fun onStop() {
        model.stop()
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        val down = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if ((up || down) && model.takesVolumeKey(up)) {
            if (event.action == KeyEvent.ACTION_DOWN) model.volumeKey(up, repeat = event.repeatCount > 0)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, RemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun open(context: Context): Boolean = runCatching { context.startActivity(intent(context)) }.isSuccess
    }
}

/** Quick settings: "Computer remote" opens [RemoteActivity]. Lit while a computer lets this phone control it. */
class RemoteTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = if (LinkRemote.computers().isNotEmpty()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        // The tile shows on the lock screen too: the remote can lock the
        // computer and press keys on it, so it opens only once the phone is unlocked.
        if (isLocked) unlockAndRun { openRemote() } else openRemote()
    }

    private fun openRemote() {
        val open = RemoteActivity.intent(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }
}
