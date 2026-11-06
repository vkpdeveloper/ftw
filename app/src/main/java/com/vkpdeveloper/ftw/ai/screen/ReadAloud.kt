package com.vkpdeveloper.ftw.ai.screen

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ai.voice.VoiceSpeaker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Read this screen aloud (N23): the screen's prose, a sentence group at a
 * time, from a media service so it keeps going with the screen off. Pause
 * stops after the current part and Resume picks up from it.
 */
class ReadAloudService : Service() {
    private lateinit var speaker: VoiceSpeaker
    private var parts = emptyList<String>()
    private var index = 0
    private var title = ""

    override fun onCreate() {
        super.onCreate()
        speaker = VoiceSpeaker(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> stop()
            else -> {
                title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
                parts = ReadAloud.parts(ReadAloud.article(intent?.getStringExtra(EXTRA_TEXT).orEmpty()))
                index = 0
                if (parts.isEmpty()) stop() else {
                    show(paused = false)
                    next()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun next() {
        val part = parts.getOrNull(index) ?: return stop()
        speaker.say(part) {
            index++
            next()
        }
    }

    private fun pause() {
        if (parts.isEmpty()) return stop()
        speaker.stop()
        show(paused = true)
    }

    private fun resume() {
        if (parts.isEmpty()) return stop()
        show(paused = false)
        next()
    }

    private fun stop() {
        speaker.stop()
        parts = emptyList()
        state.value = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun show(paused: Boolean) {
        state.value = true
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Reading aloud", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_assistant_mic)
            .setContentTitle("Reading: $title")
            .setOngoing(!paused)
            .setSilent(true)
            .addAction(0, if (paused) "Resume" else "Pause", action(if (paused) ACTION_RESUME else ACTION_PAUSE))
            .addAction(0, "Stop", action(ACTION_STOP))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun action(name: String): PendingIntent =
        PendingIntent.getService(this, name.hashCode(), Intent(this, ReadAloudService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)

    override fun onDestroy() {
        speaker.shutdown()
        state.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "read_aloud"
        private const val NOTIFICATION_ID = 7302
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_RESUME = "resume"
        private const val ACTION_STOP = "stop"

        private val state = MutableStateFlow(false)
        val reading: StateFlow<Boolean> = state

        fun start(context: Context, title: String, text: String) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, ReadAloudService::class.java).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text),
            )
        }

        fun pause(context: Context, paused: Boolean) = send(context, if (paused) ACTION_PAUSE else ACTION_RESUME)

        fun stop(context: Context) = send(context, ACTION_STOP)

        private fun send(context: Context, action: String) {
            context.startService(Intent(context, ReadAloudService::class.java).setAction(action))
        }
    }
}

object ReadAloud {
    private const val PROSE_WORDS = 6
    private const val PART_CHARS = 600

    /** The screen's prose: lines long enough to be sentences, not buttons or menus. */
    internal fun article(text: String): String {
        val lines = text.lines().map(String::trim).filter(String::isNotEmpty)
        val prose = lines.filter { it.split(' ').size >= PROSE_WORDS }
        return prose.ifEmpty { lines }.joinToString("\n")
    }

    /** Whole sentences grouped up to a short part, so Pause stops soon. */
    internal fun parts(text: String): List<String> {
        val sentences = text.split(Regex("(?<=[.!?])\\s+|\\n+")).map(String::trim).filter(String::isNotEmpty)
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        sentences.forEach { sentence ->
            if (current.isNotEmpty() && current.length + sentence.length > PART_CHARS) {
                parts += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts
    }
}
