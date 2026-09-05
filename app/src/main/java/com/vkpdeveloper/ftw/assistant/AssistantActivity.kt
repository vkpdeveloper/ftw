package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.chatgpt.ChatGptActivity
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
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
    private var permissionTrip = false
    private var startOnFocus = false
    private var speechTimeout: Job? = null
    private var acceptingSpeech = false
    private var microphoneAsked = false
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
        ContextCompat.registerReceiver(
            this,
            homeChanged,
            IntentFilter(AssistantOverlayService.HOME_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        setup = intent.getBooleanExtra(ENABLE, false) || !prefs.assistantEnabled
        startOnFocus = !setup && savedInstanceState == null
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setGravity(Gravity.BOTTOM)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setFinishOnTouchOutside(true)
        setContent {
            FtwTheme {
                val state by model.state.collectAsStateWithLifecycle()
                BackHandler { finish() }
                LaunchedEffect(state.checkingAccount, state.connected) { maybeStartListening() }
                LaunchedEffect(state.reply, listening, typing) {
                    val reply = state.reply ?: return@LaunchedEffect
                    if (
                        !listening &&
                            !typing &&
                            !reply.text.endsWith("?") &&
                            !reply.text.endsWith("؟")
                    ) {
                        delay(if (reply.completedAction) 5000 else 8000)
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
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
                        state.checkingAccount ->
                            FtwText("Checking connection...", style = FtwTheme.typography.textSmall)
                        !prefs.chatGptEnabled || !state.connected -> {
                            FtwText(
                                "Connect ChatGPT in FTW first.",
                                style = FtwTheme.typography.textMedium,
                            )
                            FtwText(
                                "Open AI",
                                modifier =
                                    Modifier.clickable {
                                            startActivity(
                                                Intent(
                                                    this@AssistantActivity,
                                                    ChatGptActivity::class.java,
                                                )
                                            )
                                            finish()
                                        }
                                        .padding(vertical = 8.dp),
                            )
                        }
                        setup -> {
                            FtwText(
                                "Tap the floating marker to speak over other apps. Your speech service handles audio; the text goes to your connected AI. Commands run immediately. No chat history is saved.",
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
                        else -> {
                            FtwText(
                                when {
                                    listening ->
                                        partial.ifBlank {
                                            if (finishingSpeech) "Finishing speech..."
                                            else "Listening..."
                                        }
                                    state.working -> "Working..."
                                    status.isNotBlank() -> status
                                    state.reply != null -> state.reply!!.text
                                    else -> "Tap Speak to begin"
                                },
                                style = FtwTheme.typography.textMedium,
                            )
                            if (state.heard.isNotBlank() && !listening)
                                FtwText(
                                    state.heard.take(160),
                                    style = FtwTheme.typography.textSmall,
                                    color = FtwTheme.colors.primaryTrans50,
                                )
                            if (typing)
                                BasicTextField(
                                    typed,
                                    { typed = it.take(2000) },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                    textStyle = FtwTheme.typography.textMedium,
                                    cursorBrush = SolidColor(FtwTheme.colors.primary),
                                )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(24.dp),
                            ) {
                                FtwText(
                                    when {
                                        state.working -> "Cancel"
                                        listening -> if (finishingSpeech) "Cancel" else "Done"
                                        typing -> "Send"
                                        else -> "Speak"
                                    },
                                    modifier =
                                        Modifier.clickable {
                                                when {
                                                    state.working -> {
                                                        finish()
                                                    }
                                                    listening ->
                                                        if (finishingSpeech) cancelSpeech()
                                                        else stopListening()
                                                    typing -> {
                                                        status = ""
                                                        model.submit(typed)
                                                        typed = ""
                                                        typing = false
                                                    }
                                                    else -> {
                                                        status = ""
                                                        startListening()
                                                    }
                                                }
                                            }
                                            .padding(vertical = 12.dp),
                                )
                                if (!state.working && !listening)
                                    FtwText(
                                        if (typing) "Use voice" else "Type instead",
                                        modifier =
                                            Modifier.clickable {
                                                    typing = !typing
                                                    status = ""
                                                }
                                                .padding(vertical = 12.dp),
                                    )
                            }
                        }
                    }
                }
            }
        }
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
        )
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
        if (startOnFocus && hasWindowFocus() && !model.state.value.checkingAccount) {
            startOnFocus = false
            if (model.state.value.connected && prefs.chatGptEnabled) startListening()
        }
    }

    private fun startListening() {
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
        status = ""
        partial = ""
        typing = false
        try {
            recognizer =
                SpeechRecognizer.createSpeechRecognizer(this).also {
                    it.setRecognitionListener(this)
                }
            acceptingSpeech = true
            listening = true
            recognizer?.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            )
            speechTimeout = lifecycleScope.launch {
                delay(20_000)
                stopListening()
            }
        } catch (_: RuntimeException) {
            cancelSpeech()
            status = "Couldn't start the microphone. Type instead."
        }
    }

    private fun stopListening() {
        if (!acceptingSpeech) return
        recognizer?.stopListening()
        awaitSpeechResult()
    }

    private fun awaitSpeechResult() {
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
        acceptingSpeech = false
        listening = false
        finishingSpeech = false
        speechTimeout?.cancel()
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    override fun onPause() {
        model.visible = false
        cancelSpeech()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!permissionTrip && !isChangingConfigurations) {
            finish()
        }
    }

    override fun finish() {
        model.visible = false
        cancelSpeech()
        model.cancel()
        super.finish()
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
        val text =
            results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
        cancelSpeech()
        status = if (text.isBlank()) "Didn't catch that. Please try again." else ""
        if (text.isNotBlank() && model.visible) model.submit(text)
    }

    override fun onError(error: Int) {
        if (!acceptingSpeech) return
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

        fun intent(context: Context, enable: Boolean = false): Intent =
            Intent(context, AssistantActivity::class.java)
                .putExtra(ENABLE, enable)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
