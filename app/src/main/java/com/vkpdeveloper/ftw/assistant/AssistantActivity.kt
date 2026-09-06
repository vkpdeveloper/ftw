package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.assistant.wake.WakeWordService
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AssistantActivity : AppCompatActivity(), RecognitionListener {
    private val model: AssistantViewModel by viewModels()
    private val prefs by lazy { Prefs(this) }
    private var recognizer: SpeechRecognizer? = null
    private var listening by mutableStateOf(false)
    private var finishingSpeech by mutableStateOf(false)
    private var setup by mutableStateOf(false)
    private var defaultLauncher by mutableStateOf(false)
    private var status by mutableStateOf("")
    private var partial by mutableStateOf("")
    private var typed by mutableStateOf("")
    private var typing by mutableStateOf(false)
    private var capsuleHeight = 0
    private var permissionTrip = false
    private var startOnFocus = false
    private var speechTimeout: Job? = null
    private var acceptingSpeech = false
    private var microphoneAsked = false
    private var speechGeneration = 0
    private var usingOnDeviceSpeech = false
    private var speechStarted = false
    private var speechEndNotified = false
    private var speechBias = emptyList<String>()
    private var supportTimeout: Job? = null
    private val homeChanged =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                refreshDefaultLauncher()
            }
        }

    private val launcherSettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            permissionTrip = false
            refreshDefaultLauncher()
        }

    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionTrip = false
            microphoneAsked = true
            status =
                if (granted) "" else "Microphone access is needed to speak. You can type instead."
            if (granted && !setup) startOnFocus = true
        }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissionTrip = false
            enableAssistant()
        }
    private val overlayPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            permissionTrip = false
            status =
                if (Settings.canDrawOverlays(this)) "" else "Allow FTW to display over other apps."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        super.onCreate(savedInstanceState)
        defaultLauncher = isDefaultLauncher()
        lifecycleScope.launch {
            speechBias = runCatching { model.speechBias() }.getOrDefault(emptyList())
        }
        ContextCompat.registerReceiver(
            this,
            homeChanged,
            IntentFilter(AssistantOverlayService.HOME_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        setup = intent.getBooleanExtra(ENABLE, false) || !prefs.assistantEnabled
        startOnFocus = !setup && savedInstanceState == null
        // The wake word released the microphone before launching us, so the session owns it
        // from here until finish().
        if (intent.getBooleanExtra(WAKE_WORD, false)) {
            WakeWordService.setSessionInProgress(this, true)
        }
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            positionWindow()
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setFinishOnTouchOutside(true)
        setContent {
            FtwTheme {
                val state by model.state.collectAsStateWithLifecycle()
                BackHandler { finish() }
                SideEffect { positionWindow() }
                LaunchedEffect(state.checkingAccount, state.connected) { maybeStartListening() }
                LaunchedEffect(state.reply) {
                    if (state.reply != null && model.visible && !isFinishing) {
                        window.decorView.performHapticFeedback(
                            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                            else HapticFeedbackConstants.CONTEXT_CLICK
                        )
                    }
                }
                LaunchedEffect(state.reply, listening, typing, state.working) {
                    val reply = state.reply ?: return@LaunchedEffect
                    if (
                        !listening &&
                            !typing &&
                            !state.working &&
                            reply.choices.isEmpty() &&
                            !reply.failed &&
                            !reply.text.endsWith("?") &&
                            !reply.text.endsWith("؟")
                    ) {
                        delay(if (reply.completedAction) 2500 else 8000)
                        if (!model.visible || isFinishing || permissionTrip) return@LaunchedEffect
                        if (reply.goHome)
                            startActivity(
                                Intent(this@AssistantActivity, MainActivity::class.java)
                                    .addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    )
                            )
                        finish()
                    }
                }
                if (!setup && defaultLauncher) {
                    val action =
                        when {
                            state.working -> "Cancel"
                            listening -> if (finishingSpeech) "Cancel" else "Done"
                            typing -> "Send"
                            state.reply?.completedAction == true && !state.reply!!.failed -> "Close"
                            else -> "Speak"
                        }
                    AssistantCapsule(
                        text =
                            when {
                                listening ->
                                    partial.ifBlank {
                                        if (finishingSpeech) "Finishing speech..."
                                        else "Listening..."
                                    }
                                state.working -> "Working..."
                                status.isNotBlank() -> status
                                state.reply != null -> state.reply!!.text
                                typing -> "Type a command"
                                else -> "Tap to speak"
                            },
                        action = action,
                        onLeft = prefs.assistantOnLeft,
                        listening = listening,
                        working = state.working,
                        typing = typing,
                        typed = typed,
                        choices =
                            if (listening || state.working) emptyList()
                            else state.reply?.choices.orEmpty(),
                        needsHelp = status.isNotBlank() && !listening && !state.working,
                        onAction = {
                            when {
                                state.working -> finish()
                                listening ->
                                    if (finishingSpeech) cancelSpeech() else stopListening()
                                typing -> {
                                    status = ""
                                    model.submit(typed)
                                    typed = ""
                                    typing = false
                                }
                                state.reply?.completedAction == true && !state.reply!!.failed ->
                                    finish()
                                else -> startListening()
                            }
                        },
                        onClose = { finish() },
                        onTyping = {
                            cancelSpeech()
                            typing = !typing
                            status = ""
                        },
                        onTyped = { typed = it.take(2000) },
                        onConfirm = {
                            status = ""
                            model.confirm(it)
                        },
                        onReject = {
                            status = ""
                            model.submit("no")
                        },
                        onHeight = ::updateCapsuleHeight,
                    )
                } else
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .background(
                                FtwTheme.colors.primaryInverse,
                                RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                            )
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            FtwText(
                                if (setup) "Enable assistant" else prefs.chatGptBotName,
                                style = FtwTheme.typography.textSmallBold,
                            )
                            FtwText(
                                "Close",
                                style = FtwTheme.typography.textSmall,
                                modifier =
                                    Modifier.clickable { finish() }
                                        .padding(start = 16.dp, bottom = 8.dp),
                            )
                        }
                        when {
                            !defaultLauncher -> {
                                FtwText(
                                    "Set FTW as your default launcher to use the assistant.",
                                    style = FtwTheme.typography.textMedium,
                                )
                                FtwText(
                                    "Choose default launcher",
                                    modifier =
                                        Modifier.clickable {
                                                permissionTrip = true
                                                launcherSettings.launch(
                                                    Intent(Settings.ACTION_HOME_SETTINGS)
                                                )
                                            }
                                            .padding(vertical = 12.dp),
                                )
                            }
                            setup -> {
                                FtwText(
                                    "Tap the floating marker to speak over other apps. Your speech service handles audio. Clear commands run locally; other requests go to your connected AI. Names of apps and permitted contacts help speech recognition. Commands run immediately. Saved memories are shared with chat, and useful facts you state can be saved quietly. No chat history is saved.",
                                    style = FtwTheme.typography.textSmall,
                                )
                                if (status.isNotBlank())
                                    FtwText(status, style = FtwTheme.typography.textSmall)
                                FtwText(
                                    "Continue",
                                    modifier =
                                        Modifier.clickable { continueSetup() }
                                            .padding(vertical = 12.dp),
                                )
                            }
                        }
                    }
            }
        }
        positionWindow()
    }

    internal fun updateCapsuleHeight(height: Int) {
        capsuleHeight = height
        positionWindow()
    }

    // Match the physical edge used by the draggable overlay, independent of text direction.
    @SuppressLint("RtlHardcoded")
    private fun positionWindow() {
        val attrs = window.attributes
        val panel = setup || !defaultLauncher
        val frame = Rect()
        window.decorView.getWindowVisibleDisplayFrame(frame)
        val markerSize = (48 * resources.displayMetrics.density).toInt()
        val availableHeight =
            if (frame.height() > 0) frame.height() else resources.displayMetrics.heightPixels
        val top =
            ((resources.displayMetrics.heightPixels - markerSize * 2).coerceAtLeast(0) *
                    prefs.assistantHeightPercent / 100)
                .coerceAtMost((availableHeight - capsuleHeight).coerceAtLeast(0))
        val gravity =
            if (panel) Gravity.BOTTOM
            else Gravity.TOP or if (prefs.assistantOnLeft) Gravity.LEFT else Gravity.RIGHT
        val width =
            if (panel) WindowManager.LayoutParams.MATCH_PARENT
            else WindowManager.LayoutParams.WRAP_CONTENT
        val y = if (panel) 0 else top
        if (
            attrs.gravity != gravity ||
                attrs.width != width ||
                attrs.y != y ||
                attrs.height != WindowManager.LayoutParams.WRAP_CONTENT
        ) {
            attrs.gravity = gravity
            attrs.width = width
            attrs.height = WindowManager.LayoutParams.WRAP_CONTENT
            attrs.x = 0
            attrs.y = y
            window.attributes = attrs
        }
    }

    private fun continueSetup() {
        if (!isDefaultLauncher()) {
            refreshDefaultLauncher()
            return
        }
        if (FtwRoot.uriString(this).isBlank()) {
            status = "Choose an FTW root folder in settings first."
            return
        }
        when {
            !Settings.canDrawOverlays(this) -> {
                permissionTrip = true
                overlayPermission.launch(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    )
                )
            }
            !microphoneAsked &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED -> {
                permissionTrip = true
                microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED -> {
                permissionTrip = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> enableAssistant()
        }
    }

    private fun enableAssistant() {
        lifecycleScope.launch {
            if (!isDefaultLauncher()) {
                refreshDefaultLauncher()
                return@launch
            }
            prefs.assistantEnabled = true
            val saved =
                runCatching { AppConfigStore.snapshotNow(this@AssistantActivity) }
                    .getOrDefault(false)
            if (!saved || !prefs.assistantEnabled) {
                prefs.assistantEnabled = false
                status = "Couldn't save this setting. Check your FTW root folder."
                return@launch
            }
            val started = AssistantOverlayService.sync(this@AssistantActivity)
            setup = false
            status =
                if (started) "Assistant enabled. Tap Speak or use the floating marker."
                else "Couldn't show the marker. Check Display over other apps access."
        }
    }

    override fun onResume() {
        super.onResume()
        model.visible = true
        AssistantOverlayService.setSessionVisible(this, true)
        WakeWordService.setSessionInProgress(this, true)
        refreshDefaultLauncher()
        if (!setup && !prefs.assistantEnabled) finish()
    }

    private fun refreshDefaultLauncher() {
        defaultLauncher = isDefaultLauncher()
        if (!defaultLauncher) {
            cancelSpeech()
            model.cancel()
            AssistantOverlayService.sync(this)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        model.visible = hasFocus
        if (hasFocus) maybeStartListening() else cancelSpeech()
    }

    private fun maybeStartListening() {
        if (startOnFocus && hasWindowFocus()) {
            startOnFocus = false
            startListening()
        }
    }

    private fun startListening(forceDefault: Boolean = false) {
        if (!hasWindowFocus() || !isDefaultLauncher() || setup || model.state.value.working) return
        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            permissionTrip = true
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status = "Speech recognition isn't available. Type instead."
            typing = true
            return
        }
        cancelSpeech()
        if (!forceDefault) speechEndNotified = false
        status = ""
        partial = ""
        typing = false
        try {
            val generation = speechGeneration
            usingOnDeviceSpeech =
                !forceDefault &&
                    Build.VERSION.SDK_INT >= 33 &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            recognizer =
                (if (usingOnDeviceSpeech && Build.VERSION.SDK_INT >= 31)
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                    else SpeechRecognizer.createSpeechRecognizer(this))
                    .also { speech ->
                        speech.setRecognitionListener(
                            object : RecognitionListener by this@AssistantActivity {
                                override fun onResults(results: Bundle?) {
                                    if (generation == speechGeneration)
                                        this@AssistantActivity.onResults(results)
                                }

                                override fun onPartialResults(results: Bundle?) {
                                    if (generation == speechGeneration)
                                        this@AssistantActivity.onPartialResults(results)
                                }

                                override fun onError(error: Int) {
                                    if (generation == speechGeneration)
                                        this@AssistantActivity.onError(error)
                                }

                                override fun onEndOfSpeech() {
                                    if (generation == speechGeneration)
                                        this@AssistantActivity.onEndOfSpeech()
                                }
                            }
                        )
                    }
            acceptingSpeech = true
            listening = true
            val language = java.util.Locale.getDefault().toLanguageTag()
            val request =
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            if (Build.VERSION.SDK_INT >= 33)
                request.putStringArrayListExtra(
                    RecognizerIntent.EXTRA_BIASING_STRINGS,
                    ArrayList(speechBias),
                )
            fun begin() {
                supportTimeout?.cancel()
                if (generation != speechGeneration || !hasWindowFocus()) return
                partial = ""
                try {
                    speechStarted = true
                    recognizer?.startListening(request)
                } catch (_: RuntimeException) {
                    if (usingOnDeviceSpeech) startListening(forceDefault = true)
                    else {
                        cancelSpeech()
                        status = "Couldn't start the microphone. Type instead."
                    }
                    return
                }
                speechTimeout = lifecycleScope.launch {
                    delay(20_000)
                    stopListening()
                }
            }
            if (usingOnDeviceSpeech && Build.VERSION.SDK_INT >= 33) {
                partial = "Preparing microphone..."
                supportTimeout = lifecycleScope.launch {
                    delay(1500)
                    if (generation == speechGeneration) startListening(forceDefault = true)
                }
                recognizer?.checkRecognitionSupport(
                    request,
                    mainExecutor,
                    object : android.speech.RecognitionSupportCallback {
                        override fun onSupportResult(support: android.speech.RecognitionSupport) {
                            if (generation != speechGeneration) return
                            val installed =
                                support.installedOnDeviceLanguages.any {
                                    it.equals(language, ignoreCase = true)
                                }
                            if (installed) begin() else startListening(forceDefault = true)
                        }

                        override fun onError(error: Int) {
                            if (generation == speechGeneration) startListening(forceDefault = true)
                        }
                    },
                )
            } else begin()
        } catch (_: RuntimeException) {
            if (usingOnDeviceSpeech && !forceDefault) startListening(forceDefault = true)
            else {
                cancelSpeech()
                status = "Couldn't start the microphone. Type instead."
            }
        }
    }

    private fun stopListening() {
        if (!acceptingSpeech) return
        if (!speechStarted) {
            cancelSpeech()
            return
        }
        recognizer?.stopListening()
        awaitSpeechResult()
    }

    private fun notifySpeechEnd() {
        if (acceptingSpeech && !speechEndNotified && model.visible) {
            speechEndNotified = true
            window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }

    private fun awaitSpeechResult() {
        notifySpeechEnd()
        speechTimeout?.cancel()
        finishingSpeech = true
        status = "Finishing speech..."
        speechTimeout = lifecycleScope.launch {
            delay(8000)
            cancelSpeech()
            status = "Didn't catch that. Please try again."
        }
    }

    private fun cancelSpeech() {
        speechGeneration++
        speechStarted = false
        supportTimeout?.cancel()
        acceptingSpeech = false
        listening = false
        finishingSpeech = false
        speechTimeout?.cancel()
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    override fun onPause() {
        AssistantOverlayService.setSessionVisible(this, false)
        model.visible = false
        cancelSpeech()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!permissionTrip && !isChangingConfigurations && !isFinishing) {
            finish()
        }
    }

    override fun finish() {
        if (isFinishing) return
        model.visible = false
        cancelSpeech()
        model.cancel()
        WakeWordService.setSessionInProgress(this, false)
        // This translucent activity owns a separate, temporary task. Leaving the empty
        // task behind can expose the system task switcher when the capsule disappears.
        if (isTaskRoot) super.finishAndRemoveTask() else super.finish()
    }

    override fun onDestroy() {
        cancelSpeech()
        unregisterReceiver(homeChanged)
        super.onDestroy()
    }

    override fun onReadyForSpeech(params: Bundle?) = Unit

    override fun onBeginningOfSpeech() = Unit

    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() {
        if (acceptingSpeech) awaitSpeechResult()
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onPartialResults(partialResults: Bundle?) {
        if (acceptingSpeech)
            partial =
                partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
    }

    override fun onResults(results: Bundle?) {
        if (!acceptingSpeech) return
        val alternatives =
            results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                .orEmpty()
                .filter { it.isNotBlank() }
                .take(5)
        val text = alternatives.firstOrNull().orEmpty()
        if (text.isNotBlank()) notifySpeechEnd()
        cancelSpeech()
        status = if (text.isBlank()) "Didn't catch that. Please try again." else ""
        if (text.isNotBlank() && model.visible) model.submit(text, alternatives.drop(1))
    }

    override fun onError(error: Int) {
        if (!acceptingSpeech) return
        if (
            usingOnDeviceSpeech &&
                error in
                    listOf(
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                        SpeechRecognizer.ERROR_CLIENT,
                        SpeechRecognizer.ERROR_SERVER,
                        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
                    )
        ) {
            startListening(forceDefault = true)
            partial = "Please speak again. Using your default speech service."
            return
        }
        cancelSpeech()
        status =
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    "Allow microphone access to speak."
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "Speech connection failed. Please try again."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microphone is busy. Please try again."
                else -> "Didn't catch that. Please try again."
            }
    }

    companion object {
        private const val ENABLE = "enable_assistant"
        private const val WAKE_WORD = "started_by_wake_word"

        fun intent(context: Context, enable: Boolean = false): Intent =
            Intent(context, AssistantActivity::class.java)
                .putExtra(ENABLE, enable)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Opens the capsule already listening, the way a marker tap does. */
        fun wakeWordIntent(context: Context): Intent = intent(context).putExtra(WAKE_WORD, true)
    }
}
