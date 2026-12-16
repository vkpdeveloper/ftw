package com.vkpdeveloper.ftw.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.vkpdeveloper.ftw.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Pairing Dev Mode's debugging lane, the one step that stays the person's:
 * Wireless debugging shows a six-digit code only while its pairing screen is
 * open, so CalmOS asks for the code in a notification they can answer without
 * leaving that screen (the way other on-phone adb apps do it).
 */
object DevShellPairing {
    private const val CHANNEL = "dev_mode"
    private const val ID = 0x0de7
    private const val KEY_CODE = "code"
    const val ACTION_CODE = "com.vkpdeveloper.ftw.DEV_PAIR_CODE"

    /**
     * Shows the notification that takes the code, and opens Developer options
     * for the person. False when CalmOS's notifications are off, since the code
     * is typed in one.
     */
    fun start(context: Context): Boolean {
        if (!DevShell.supported()) return false
        if (!canNotify(context)) return false
        show(context, "Pair Dev Mode's debugging lane", "In Wireless debugging, tap \"Pair device with pairing code\", then type the code here.", askCode = true)
        val open = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(open) }
        return true
    }

    private fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = nm.getNotificationChannel(CHANNEL)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    internal fun onCode(context: Context, code: String) {
        val app = context.applicationContext
        if (!DevShell.enabled(app) || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return cancel(app)
        if (code.length != 6) return show(app, "Pair Dev Mode's debugging lane", "Type the six-digit code that Wireless debugging shows.", askCode = true)
        show(app, "Pairing…", "Checking the code with Wireless debugging.", askCode = false)
        Link.scope.launch(Dispatchers.IO) {
            DevShell.pair(app, code)
                .onSuccess { show(app, "Debugging lane paired", "Dev Mode can now install, read logs and run test commands without a tap.", askCode = false, done = true) }
                .onFailure { if (it is DevShell.Abandoned || !DevShell.enabled(app)) cancel(app) else show(app, "Pairing didn't work", it.message ?: "Try again with a new code.", askCode = true) }
        }
    }

    private fun show(context: Context, title: String, text: String, askCode: Boolean, done: Boolean = false) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Dev Mode", NotificationManager.IMPORTANCE_HIGH))
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setAutoCancel(done)
            .setOngoing(!done)
        if (askCode) {
            val input = RemoteInput.Builder(KEY_CODE).setLabel("Pairing code").build()
            val reply = PendingIntent.getBroadcast(
                context, ID,
                Intent(context, DevPairReceiver::class.java).setAction(ACTION_CODE),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0),
            )
            builder.addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_computer_tile, "Enter code", reply).addRemoteInput(input).build(),
            )
        }
        runCatching { nm.notify(ID, builder.build()) }
    }

    internal fun codeFrom(intent: Intent): String? = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()
        ?.filter { it.isDigit() }?.takeIf { it.length == 6 }
}

/** The pairing notification's reply with the Wireless debugging code. */
class DevPairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DevShellPairing.ACTION_CODE) return
        DevShellPairing.onCode(context, DevShellPairing.codeFrom(intent).orEmpty())
    }
}
