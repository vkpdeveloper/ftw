package com.vkpdeveloper.ftw.assistant.wake

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.assistant.AssistantActivity
import com.vkpdeveloper.ftw.assistant.AssistantOverlayService
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import kotlin.concurrent.thread

/**
 * Listens for "activate" and hands the microphone to the assistant capsule.
 *
 * Separate from [AssistantOverlayService] on purpose: the marker must survive when listening
 * stops, and a microphone foreground service has stricter rules than a specialUse one. Android
 * forbids creating this service from the background, so [sync] may only be called from a visible
 * FTW activity.
 */
class WakeWordService : Service() {
    private val prefs by lazy { Prefs(this) }
    private val sharedPrefs by lazy { getSharedPreferences("com.vkpdeveloper.ftw", MODE_PRIVATE) }
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val power by lazy { getSystemService(POWER_SERVICE) as PowerManager }
    private val keyguard by lazy { getSystemService(KEYGUARD_SERVICE) as KeyguardManager }

    private val main = Handler(Looper.getMainLooper())
    private var capture: Thread? = null
    @Volatile private var capturing = false
    @Volatile private var microphoneSilenced = false
    private val cooldown = WakeWordCooldown()

    private val systemEvents =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = evaluate()
        }
    private val preferenceChanges =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (
                key == null ||
                    key == "ASSISTANT_WAKE_WORD_ENABLED" ||
                    key == "ASSISTANT_ENABLED" ||
                    key == "CHAT_GPT_ENABLED"
            ) {
                evaluate()
            }
        }

    // Losing microphone contention to another app yields silence rather than an error, so the
    // only reliable signal is the system telling us our client was silenced.
    private val recordingCallback: AudioManager.AudioRecordingCallback? =
        if (Build.VERSION.SDK_INT >= 29) {
            object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(
                    configs: MutableList<android.media.AudioRecordingConfiguration>?
                ) {
                    val silenced =
                        configs?.any { it.clientAudioSessionId == sessionId && it.isClientSilenced }
                            ?: false
                    if (silenced != microphoneSilenced) {
                        microphoneSilenced = silenced
                        evaluate()
                    }
                }
            }
        } else null

    @Volatile private var sessionId = AudioManager.AUDIO_SESSION_ID_GENERATE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        enterForeground()
        sharedPrefs.registerOnSharedPreferenceChangeListener(preferenceChanges)
        ContextCompat.registerReceiver(
            this,
            systemEvents,
            // The screen actions may not be declared in a manifest, so they are registered here.
            IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(AssistantOverlayService.HOME_CHANGED)
                addAction(SESSION_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // Registered before startRecording so a silenced client is caught from the first frame.
        val callback = recordingCallback
        if (Build.VERSION.SDK_INT >= 29 && callback != null) {
            audio.registerAudioRecordingCallback(callback, null)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground()
        if (intent?.action == STOP) {
            prefs.assistantWakeWordEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        evaluate()
        return START_STICKY
    }

    private fun conditions(): WakeWordConditions =
        WakeWordConditions(
            wakeWordEnabled = prefs.assistantWakeWordEnabled,
            assistantEnabled = prefs.assistantEnabled,
            chatGptEnabled = prefs.chatGptEnabled,
            defaultLauncher = isDefaultLauncher(),
            screenOn = power.isInteractive,
            unlocked = !keyguard.isKeyguardLocked,
            microphonePermission =
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED,
            microphoneAvailable =
                !microphoneSilenced &&
                    audio.mode != AudioManager.MODE_IN_CALL &&
                    audio.mode != AudioManager.MODE_IN_COMMUNICATION,
            modelsReady = WakeWordModels.ready(this),
            sessionInProgress = sessionInProgress,
        )

    @Synchronized
    private fun evaluate() {
        val conditions = conditions()
        if (WakeWordEligibility.shouldStopService(conditions)) {
            stopCapture()
            stopSelf()
            return
        }
        if (WakeWordEligibility.shouldListen(conditions)) startCapture() else stopCapture()
    }

    @SuppressLint("MissingPermission")
    private fun startCapture() {
        if (capturing) return
        capturing = true
        capture = thread(name = "ftw-wake-word") { listen() }
    }

    private fun stopCapture() {
        capturing = false
        // A detection calls back into evaluate from the capture thread itself, which must
        // never wait on its own join.
        capture?.takeIf { it != Thread.currentThread() }?.let { runCatching { it.join(1000) } }
        capture = null
    }

    /** Runs off the main thread: model inference on every 100 ms of audio would stall the UI. */
    @SuppressLint("MissingPermission")
    private fun listen() {
        val detector: WakeWordDetector = SherpaWakeWordDetector(this)
        if (!detector.start()) {
            capturing = false
            return
        }
        var record: AudioRecord? = null
        var detected = false
        try {
            val minimum =
                AudioRecord.getMinBufferSize(
                    WakeWordDetector.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            if (minimum <= 0) return
            val chunk = WakeWordDetector.SAMPLE_RATE / 10
            val opened =
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    WakeWordDetector.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minimum, chunk * 2 * 2),
                )
            record = opened
            if (opened.state != AudioRecord.STATE_INITIALIZED) return
            sessionId = opened.audioSessionId
            microphoneSilenced = false
            opened.startRecording()
            val pcm = ShortArray(chunk)
            val samples = FloatArray(chunk)
            while (capturing) {
                val read = opened.read(pcm, 0, pcm.size)
                if (read <= 0) continue
                for (index in 0 until read) samples[index] = pcm[index] / 32768f
                if (!detector.accept(samples, read)) continue
                // Detections whose audio overlapped a recent handoff are dropped, so one
                // spoken "activate" cannot open the capsule twice.
                if (!cooldown.accept(SystemClock.elapsedRealtime())) continue
                detected = true
                capturing = false
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Wake word capture stopped", error)
        } finally {
            // The microphone is released in full before the capsule opens, so speech
            // recognition is never competing with us for it.
            record?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
            detector.stop()
            capturing = false
        }
        if (detected) fire()
    }

    /** Runs on the capture thread, after the microphone has already been released. */
    private fun fire() {
        sessionInProgress = true
        runCatching { startActivity(AssistantActivity.wakeWordIntent(this)) }
            .onFailure {
                Log.w(TAG, "Couldn't open the assistant", it)
                sessionInProgress = false
                main.post { evaluate() }
            }
    }

    private fun enterForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Assistant", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stop =
            PendingIntent.getService(
                this,
                2,
                Intent(this, javaClass).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_assistant_mic)
                .setContentTitle("FTW assistant")
                .setContentText("Listening for \"activate\"")
                .addAction(0, "Turn off", stop)
                .setOngoing(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
        ServiceCompat.startForeground(
            this,
            732,
            notification,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
        )
    }

    override fun onDestroy() {
        stopCapture()
        val callback = recordingCallback
        if (Build.VERSION.SDK_INT >= 29 && callback != null) {
            runCatching { audio.unregisterAudioRecordingCallback(callback) }
        }
        sharedPrefs.unregisterOnSharedPreferenceChangeListener(preferenceChanges)
        runCatching { unregisterReceiver(systemEvents) }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FtwWakeWord"
        private const val CHANNEL = "ftw_assistant"
        private const val STOP = "assistant.wake.stop"
        private const val SESSION_CHANGED = "com.vkpdeveloper.ftw.assistant.wake.SESSION"

        /**
         * The detector stays released for a whole assistant session, transcript through reply, so
         * it can never compete with speech recognition for the microphone.
         */
        @Volatile private var sessionInProgress = false

        fun setSessionInProgress(context: Context, inProgress: Boolean) {
            if (sessionInProgress == inProgress) return
            sessionInProgress = inProgress
            context.sendBroadcast(Intent(SESSION_CHANGED).setPackage(context.packageName))
        }

        fun enabled(context: Context): Boolean =
            Prefs(context).let {
                it.assistantWakeWordEnabled &&
                    it.assistantEnabled &&
                    it.chatGptEnabled &&
                    context.isDefaultLauncher() &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED &&
                    WakeWordModels.ready(context)
            }

        /**
         * Starts or stops the microphone service. A microphone foreground service cannot be
         * created while the app is in the background, so this may only be called from a visible
         * FTW activity. Everything else routes through the receivers above.
         */
        fun sync(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            if (enabled(context)) {
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Couldn't start listening for the wake word", error)
                    context.stopService(intent)
                }
            } else {
                context.stopService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            context.stopService(intent)
        }
    }
}
