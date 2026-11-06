package com.vkpdeveloper.ftw.ai.voice

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.capture.CaptureActivity
import com.vkpdeveloper.ftw.assistant.AssistantActivity

/**
 * Every way to reach FTW's assistant from outside FTW: the headset button's
 * long press (N57) and the Ask, Talk and Capture shortcuts on FTW's icon
 * (N94). Enabled only with AI on, with the other assistant components.
 */
class AskEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val next = when (intent?.action) {
            // The answer comes back in the ear.
            Intent.ACTION_VOICE_COMMAND, ACTION_TALK -> AssistantActivity.intent(this, talk = true)
            ACTION_CAPTURE -> CaptureActivity.intent(this)
            else -> AssistantActivity.intent(this)
        }
        if (AiGate.isOn(this)) startActivity(next)
        finish()
    }

    companion object {
        const val ACTION_ASK = "com.vkpdeveloper.ftw.action.ASK"
        const val ACTION_TALK = "com.vkpdeveloper.ftw.action.TALK"
        const val ACTION_CAPTURE = "com.vkpdeveloper.ftw.action.CAPTURE"
    }
}

/** Ask, Talk and Capture when holding FTW's icon in any launcher, only while AI is on. */
object AskShortcuts {
    fun sync(context: Context, on: Boolean) {
        runCatching {
            if (!on) {
                ShortcutManagerCompat.removeDynamicShortcuts(context, IDS)
                return
            }
            val icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher)
            val shortcuts = listOf(
                Triple("ask", "Ask", AskEntryActivity.ACTION_ASK),
                Triple("talk", "Talk", AskEntryActivity.ACTION_TALK),
                Triple("capture", "Capture", AskEntryActivity.ACTION_CAPTURE),
            ).mapIndexed { rank, (id, label, action) ->
                ShortcutInfoCompat.Builder(context, id)
                    .setShortLabel(label)
                    .setIcon(icon)
                    .setRank(rank)
                    .setIntent(Intent(action).setClass(context, AskEntryActivity::class.java))
                    .build()
            }
            ShortcutManagerCompat.addDynamicShortcuts(context, shortcuts)
        }
    }

    private val IDS = listOf("ask", "talk", "capture")
}

/** Quick Settings "Ask FTW": a tap opens the assistant; holding it opens Settings > AI. */
@RequiresApi(Build.VERSION_CODES.N)
class AskTileService : TileService() {
    override fun onClick() {
        super.onClick()
        val intent = AssistantActivity.intent(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
