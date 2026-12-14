package com.vkpdeveloper.ftw.profiles

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.link.PhoneMicActivity
import com.vkpdeveloper.ftw.link.PhoneMicTileService

object ProfileTile {
    fun refresh(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching { TileService.requestListeningState(context, ComponentName(context, ProfileTileService::class.java)) }
    }
}

/** Quick Settings tile: shows the profile that is on; a tap moves to the next one. */
@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val snap = ProfileStore.snapshot(this)
        tile.label = snap.active.name
        tile.state = if (snap.multiple) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val snap = ProfileStore.snapshot(this)
        if (!snap.multiple) return
        val index = snap.profiles.indexOfFirst { it.id == snap.activeId }
        val next = snap.profiles[(index + 1) % snap.profiles.size]
        ProfileAuto.switchManually(this, next.id, com.vkpdeveloper.ftw.analytics.Analytics.Source.QUICK_TILE)
        onStartListening()
    }
}

/**
 * Opens home with the profile list. Reached by holding the Quick Settings
 * tile, and from Android's Modes settings, which link each profile's Do Not
 * Disturb mode back here.
 */
class ProfileTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Holding the Phone mic tile opens its hold-to-talk pad.
        val tile = intent?.let { IntentCompat.getParcelableExtra(it, Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java) }
        if (tile?.className == PhoneMicTileService::class.java.name) {
            startActivity(PhoneMicActivity.pad(this))
            finish()
            return
        }
        ProfileAuto.requestList()
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
        finish()
    }
}
