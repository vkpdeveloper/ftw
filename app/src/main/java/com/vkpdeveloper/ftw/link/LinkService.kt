package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.AssistantHandoff

/**
 * A quiet "Connected to <name>" notification while a computer is connected,
 * as a connectedDevice foreground service, so Android keeps the network
 * and the process up while the phone sits in a pocket.
 *
 * Computers dial in while ftw is usually in the background, and Android 12+
 * only lets a background app start a foreground service under an
 * exemption. The ones ftw meets are: being on screen (home is visible most
 * of the time), and the person turning off battery optimization for ftw.
 * When neither holds at connect time the start is refused; the connection
 * keeps running in-process, held up by the bound notification listener, and
 * the service is started the next time an ftw screen resumes.
 */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val names = Link.readyConnections.map { it.peerName }.distinct()
        val notification = notification(this, names)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        val started = runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type) }
        if (started.isFailure) Log.w(TAG, "Could not go foreground", started.exceptionOrNull())
        if (names.isEmpty() || started.isFailure) {
            running = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LinkService"
        private const val CHANNEL = "link_connected"
        private const val NOTIFICATION_ID = 0x11_4C
        @Volatile private var running = false
        @Volatile private var lastNames: List<String> = emptyList()
        @Volatile private var lastMic = false
        private var watchingScreens = false

        /** Starts, refreshes or stops the service to match the connected computers. */
        fun update(context: Context) {
            val app = context.applicationContext
            watchScreens(app)
            ComputerTile.refresh(app)
            val names = Link.readyConnections.map { it.peerName }.distinct()
            if (names.isEmpty()) {
                lastNames = names
                if (running) app.stopService(Intent(app, LinkService::class.java))
                running = false
                return
            }
            val mic = PhoneMic.available(app)
            if (running && names == lastNames && mic == lastMic) return
            lastNames = names
            lastMic = mic
            if (running) {
                // Already foreground: just refresh the names.
                runCatching { app.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(app, names)) }
                return
            }
            val result = runCatching { ContextCompat.startForegroundService(app, Intent(app, LinkService::class.java)) }
            running = result.isSuccess
            if (result.isFailure) Log.i(TAG, "Foreground start not allowed now, staying in-process", result.exceptionOrNull())
        }

        /** Retries a refused start once an ftw screen is in front. */
        @Synchronized
        private fun watchScreens(app: Context) {
            if (watchingScreens || app !is Application) return
            watchingScreens = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    if (!running && Link.hasReady) update(app)
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            })
        }

        @VisibleForTesting
        internal fun notification(
            context: Context,
            names: List<String>,
            mic: Boolean = PhoneMic.available(context),
        ): android.app.Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Connected computers", NotificationManager.IMPORTANCE_MIN).apply {
                        setShowBadge(false)
                    },
                )
            }
            val who = when (names.size) {
                0 -> "a computer"
                1 -> names[0]
                else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
            }
            // Opens the see-through screen the tile uses: only a focused app may read the clipboard.
            val sendClipboard = PendingIntent.getActivity(
                context,
                0,
                Intent(context, SendToComputerActivity::class.java)
                    .setAction(SendToComputerActivity.ACTION_CLIPBOARD)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val sendScreenshot = PendingIntent.getActivity(
                context,
                2,
                Intent(context, SendToComputerActivity::class.java)
                    .setAction(SendToComputerActivity.ACTION_SCREENSHOT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // Through the see-through screen too: Android starts the mic only while the app is in front.
            val useAsMic = if (mic) {
                PendingIntent.getActivity(
                    context,
                    3,
                    PhoneMicActivity.toggle(context, null),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            } else {
                null
            }
            val openComputers = PendingIntent.getActivity(
                context,
                1,
                AssistantHandoff.intent(context, AssistantHandoff.COMPUTERS_SETTINGS),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val title = "Connected to $who"
            // Android's own action buttons share one row and cut these labels short, so each gets its own line.
            val open = RemoteViews(context.packageName, R.layout.notification_connected).apply {
                setTextViewText(R.id.connected_title, title)
                setOnClickPendingIntent(R.id.connected_clipboard, sendClipboard)
                setOnClickPendingIntent(R.id.connected_screenshot, sendScreenshot)
                if (useAsMic != null) {
                    setViewVisibility(R.id.connected_mic, View.VISIBLE)
                    setOnClickPendingIntent(R.id.connected_mic, useAsMic)
                }
            }
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_computer_tile)
                .setContentTitle(title)
                .setContentIntent(openComputers)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomBigContentView(open)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setSilent(true)
                .setOngoing(true)
                .setShowWhen(false)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
