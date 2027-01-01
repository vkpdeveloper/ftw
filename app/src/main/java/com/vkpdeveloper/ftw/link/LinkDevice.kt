package com.vkpdeveloper.ftw.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject

/**
 * `device`: battery, ringer and Do Not Disturb, plus find my phone. The
 * status also carries what computers do during Do Not Disturb ([LinkDnd]).
 */
object LinkDevice {
    private const val RING_CHANNEL = "link_find_phone"
    private const val RING_NOTIFICATION = 0x11_4E
    private const val ACTION_STOP_RING = "com.vkpdeveloper.ftw.link.STOP_RING"

    private var receiver: BroadcastReceiver? = null
    private var lastSent: String? = null
    private var player: MediaPlayer? = null
    private var restoreVolume: Int? = null
    private var restoreFilter: Int? = null

    fun start(context: Context) {
        if (receiver != null) return
        val app = context.applicationContext
        val watcher = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = publish(app)
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        ContextCompat.registerReceiver(app, watcher, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = watcher
    }

    fun stop(context: Context) {
        receiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        receiver = null
        lastSent = null
        stopRing(context)
    }

    /** A Do Not Disturb switch in Settings > Computers changed; sent only while watching. */
    fun refresh(context: Context) {
        if (receiver != null) publish(context.applicationContext)
    }

    /** Battery changes many times a minute while charging; only real changes go out. */
    @Synchronized
    private fun publish(context: Context) {
        val status = status(context)
        val text = status.toString()
        if (text == lastSent) return
        lastSent = text
        Link.broadcast(status)
    }

    fun status(context: Context): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val audio = context.getSystemService(AudioManager::class.java)
        val nm = context.getSystemService(NotificationManager::class.java)
        val prefs = Prefs(context)
        return JSONObject()
            .put("t", "device.status")
            .put("battery", if (level >= 0 && scale > 0) level * 100 / scale else JSONObject.NULL)
            .put("charging", plugged != 0)
            .put(
                "ringer",
                when (audio.ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> "silent"
                    AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                    else -> "normal"
                },
            )
            .put("dnd", nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL)
            .put("dndSync", prefs.companionDndSync)
            .put("dndShow", LinkDnd.showDuring(prefs.companionDndSync, prefs.companionNotifyDuringDnd))
    }

    fun setRinger(context: Context, mode: String) {
        val audio = context.getSystemService(AudioManager::class.java)
        val target = when (mode) {
            "normal" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent" -> AudioManager.RINGER_MODE_SILENT
            else -> throw LinkError.failed("Unknown ringer mode")
        }
        // Android counts silent (and leaving it) as a Do Not Disturb change.
        try {
            audio.ringerMode = target
        } catch (e: SecurityException) {
            throw LinkError.denied("Turn on Do Not Disturb access for CalmOS")
        }
    }

    fun setDnd(context: Context, on: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) throw LinkError.denied("Turn on Do Not Disturb access for CalmOS")
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
    }

    /**
     * `device.volume`: the media volume, a [step] up or down or set to [level],
     * shown on the phone with its own volume panel. Nothing changes with
     * neither. Answers the level after, and its top.
     */
    fun volume(context: Context, step: Int, level: Int?): JSONObject {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.isVolumeFixed) throw LinkError.unsupported("This phone's volume can't change")
        val stream = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream)
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audio.getStreamMinVolume(stream) else 0
        val now = audio.getStreamVolume(stream)
        val target = volumeTarget(now, min, max, step, level)
        if (target != now) audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
        // Some phones keep the volume to their own notches and put a near value back; a step then goes as the volume keys do.
        if (level == null && step != 0 && target != now && audio.getStreamVolume(stream) == now) {
            audio.adjustStreamVolume(stream, if (step > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
        return JSONObject().put("level", audio.getStreamVolume(stream)).put("min", min).put("max", max).put("was", now)
    }

    /** The volume keys' notches on a stream's range: 15 of them, as Android's own media stream has (OnePlus scales 0 to 160). */
    private const val NOTCHES = 15

    /**
     * Where [step] (in notches, a fifteenth of the range, at least 1) or [level]
     * takes a volume of [now], kept to [min]..[max]; [level] wins when both come.
     */
    fun volumeTarget(now: Int, min: Int, max: Int, step: Int, level: Int?): Int {
        if (max <= min) return now
        val notch = maxOf(1, (max - min) / NOTCHES)
        val wanted = level ?: (now + step.coerceIn(-(max - min), max - min) * notch)
        return wanted.coerceIn(min, max)
    }

    /** Loud on the alarm stream, even on silent, until stopped from the computer or the notification. */
    fun ring(context: Context, on: Boolean, from: String) {
        val app = context.applicationContext
        if (!on) return stopRing(app)
        if (player != null) return
        val audio = app.getSystemService(AudioManager::class.java)
        val nm = app.getSystemService(NotificationManager::class.java)
        // Total silence mutes alarms too; let alarms through while it rings.
        if (nm.isNotificationPolicyAccessGranted && nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            restoreFilter = NotificationManager.INTERRUPTION_FILTER_NONE
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        }
        restoreVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(app, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrElse { throw LinkError.failed("Could not play a sound") }
        showRingNotification(app, nm, from)
    }

    val ringing get() = player != null

    fun stopRing(context: Context) {
        val app = context.applicationContext
        val playing = player ?: return
        player = null
        runCatching { playing.stop() }
        playing.release()
        val audio = app.getSystemService(AudioManager::class.java)
        restoreVolume?.let { audio.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) }
        restoreVolume = null
        val nm = app.getSystemService(NotificationManager::class.java)
        restoreFilter?.let { if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(it) }
        restoreFilter = null
        nm.cancel(RING_NOTIFICATION)
    }

    private fun showRingNotification(context: Context, nm: NotificationManager, from: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(RING_CHANNEL, "Find my phone", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                },
            )
        }
        val stop = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, StopRingReceiver::class.java).setAction(ACTION_STOP_RING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, RING_CHANNEL)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Ringing from $from")
            .setContentText("Tap to stop")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(stop)
            .setDeleteIntent(stop)
            .setFullScreenIntent(stop, false)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .build()
        runCatching { nm.notify(RING_NOTIFICATION, notification) }
    }

    class StopRingReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            stopRing(context)
        }
    }
}
