package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.WebSearch
import com.vkpdeveloper.ftw.helper.openUrl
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
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.ContactsContract
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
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
    private var defaultLauncher by mutableStateOf(false)
    private var status by mutableStateOf("")
    private var partial by mutableStateOf("")
    private var typed by mutableStateOf("")
    private var typing by mutableStateOf(false)
    // A card the assistant opened (the spend card) takes focus; the close wait restarts once it is gone.
    private var focused by mutableStateOf(true)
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
    private var speechHints = AssistantTools.SpeechHints(emptyList(), emptyList())
    private var supportTimeout: Job? = null
    private var focusLoss: Job? = null
    /** What the user asked before connecting their account, offered again once connected. */
    private var askAgain by mutableStateOf("")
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
            if (granted) startOnFocus = true
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        super.onCreate(savedInstanceState)
        if (!AiGate.isOn(this)) {
            finish()
            return
        }
        // This can open before the rest of the app has run.
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        defaultLauncher = isDefaultLauncher()
        // So the first listen finds the on-device speech check already done.
        OnDeviceSpeech.warm(this)
        lifecycleScope.launch {
            runCatching { model.speechHints() }.onSuccess { speechHints = it }
        }
        ContextCompat.registerReceiver(
            this,
            homeChanged,
            IntentFilter(HOME_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        startOnFocus = savedInstanceState == null
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.decorView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            positionWindow()
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // The keyboard opening or closing moves the capsule.
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            view.post { positionWindow() }
            ViewCompat.onApplyWindowInsets(view, insets)
        }
        setFinishOnTouchOutside(true)
        setContent {
            FtwTheme {
                ToastHost()
                val state by model.state.collectAsStateWithLifecycle()
                var touches by remember { mutableIntStateOf(0) }
                BackHandler { finish() }
                SideEffect { positionWindow() }
                LaunchedEffect(state.checkingAccount, state.connected) {
                    if (!state.checkingAccount && state.connected && prefs.assistantAskAgain.isNotBlank()) {
                        askAgain = prefs.assistantAskAgain
                        prefs.assistantAskAgain = ""
                        startOnFocus = false
                    }
                    maybeStartListening()
                }
                LaunchedEffect(state.reply) {
                    if (state.reply != null && model.visible && !isFinishing) {
                        window.decorView.performHapticFeedback(
                            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                            else HapticFeedbackConstants.CONTEXT_CLICK
                        )
                    }
                }
                // A touch restarts the wait, so a reply being read never vanishes under a finger.
                LaunchedEffect(state.reply, listening, typing, state.working, touches, askAgain, focused) {
                    val reply = state.reply ?: return@LaunchedEffect
                    if (
                        !focused ||
                            listening ||
                            typing ||
                            state.working ||
                            askAgain.isNotBlank() ||
                            reply.choices.isNotEmpty() ||
                            reply.link?.waits == true ||
                            reply.text.endsWith("?") ||
                            reply.text.endsWith("؟")
                    )
                        return@LaunchedEffect
                    delay(closeDelay(reply))
                    if (!model.visible || isFinishing || permissionTrip) return@LaunchedEffect
                    if (reply.goHome)
                        startActivity(
                            Intent(this@AssistantActivity, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        )
                    finish()
                }
                if (defaultLauncher) {
                    val reply = state.reply
                    val action =
                        when {
                            state.working -> "Cancel"
                            listening -> if (finishingSpeech) "Cancel" else "Done"
                            typing -> if (typed.isBlank()) "Speak" else "Send"
                            reply?.completedAction == true && !reply.failed -> "Close"
                            else -> "Speak"
                        }
                    val idle = !listening && !state.working && !typing
                    AssistantCapsule(
                        text =
                            when {
                                listening ->
                                    partial.ifBlank {
                                        if (finishingSpeech) "Finishing speech..." else "Listening..."
                                    }
                                state.working -> state.progress.ifBlank { "Working..." }
                                status.isNotBlank() -> status
                                askAgain.isNotBlank() -> "Connected. Ask \"$askAgain\" again?"
                                reply != null -> reply.text
                                typing -> TYPE_PROMPT
                                else -> "Tap to speak"
                            },
                        action = action,
                        listening = listening,
                        typing = typing,
                        typed = typed,
                        announce = !(listening && partial.isNotBlank()),
                        tall = idle && reply != null && status.isBlank(),
                        choices = if (idle) reply?.choices.orEmpty() else emptyList(),
                        actions = if (idle) capsuleActions(reply, state.canRetry) else emptyList(),
                        onAction = {
                            when {
                                state.working -> finish()
                                listening -> if (finishingSpeech) cancelSpeech() else stopListening()
                                typing && typed.isBlank() -> startListening()
                                typing -> {
                                    status = ""
                                    model.submit(typed)
                                    typed = ""
                                    typing = false
                                }
                                reply?.completedAction == true && !reply.failed -> finish()
                                else -> startListening()
                            }
                        },
                        onClose = { finish() },
                        onTyping = ::startTyping,
                        onTyped = { typed = it.take(2000) },
                        onConfirm = {
                            status = ""
                            model.confirm(it)
                        },
                        onReject = {
                            status = ""
                            model.submit("no")
                        },
                        onTouch = { touches++ },
                        onHeight = ::updateCapsuleHeight,
                    )
                } else
                    FtwSheet(onDismiss = { finish() }, title = prefs.chatGptBotName) {
                        SheetText("Set FTW as your home app to use the assistant.")
                        SolidButton(text = "Choose home app", modifier = Modifier.padding(top = 12.dp)) {
                            permissionTrip = true
                            launcherSettings.launch(Intent(Settings.ACTION_HOME_SETTINGS))
                        }
                    }
            }
        }
        positionWindow()
    }

    /** The ways forward a reply offers besides the round button. */
    private fun capsuleActions(reply: AssistantReply?, canRetry: Boolean): List<CapsuleAction> {
        if (askAgain.isNotBlank())
            return listOf(
                CapsuleAction("Ask again") {
                    val text = askAgain
                    askAgain = ""
                    model.submit(text)
                }
            )
        if (status.isNotBlank() && !typing)
            return listOf(CapsuleAction("Type instead", ::startTyping))
        val actions = mutableListOf<CapsuleAction>()
        when (reply?.link) {
            AssistantLink.OPEN_CONTACTS ->
                actions += CapsuleAction(AssistantLink.OPEN_CONTACTS.label) {
                    runCatching {
                        startActivity(
                            Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    finish()
                }
            AssistantLink.CONNECT ->
                actions += CapsuleAction(AssistantLink.CONNECT.label) {
                    prefs.assistantAskAgain = model.state.value.heard
                    handOff(AssistantHandoff.AI_SETTINGS)
                }
            AssistantLink.END_DEEP_MODE ->
                actions += CapsuleAction(AssistantLink.END_DEEP_MODE.label) {
                    handOff(AssistantHandoff.DEEP_MODE_END)
                }
            null -> Unit
        }
        reply?.memorySuggestion?.let { suggestion ->
            actions += CapsuleAction("Remember: ${suggestion.answer.take(40)}") { model.remember(suggestion) }
        }
        reply?.sources?.forEach { url ->
            actions += CapsuleAction(WebSearch.domain(url)) {
                runCatching { openUrl(url) }
                finish()
            }
        }
        if (reply?.failed == true && canRetry) actions += CapsuleAction("Try again") { model.retry() }
        return actions
    }

    private fun handOff(handoff: AssistantHandoff) {
        startActivity(AssistantHandoff.intent(this, handoff))
        finish()
    }

    private fun startTyping() {
        cancelSpeech()
        typing = !typing
        status = ""
        askAgain = ""
    }

    /** Long enough to read the reply, longer for TalkBack users who asked for it. */
    private fun closeDelay(reply: AssistantReply): Long {
        // A Remember or source chip stays long enough to reach for it.
        val base = readingTime(reply.text, reply.failed).let {
            if (reply.memorySuggestion != null || reply.sources.isNotEmpty()) maxOf(it, 5000) else it
        }
        if (Build.VERSION.SDK_INT < 29) return base
        val accessibility = getSystemService(AccessibilityManager::class.java) ?: return base
        return accessibility
            .getRecommendedTimeoutMillis(base.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT)
            .toLong()
    }

    internal fun updateCapsuleHeight(height: Int) {
        capsuleHeight = height
        positionWindow()
    }

    // The physical right edge, independent of text direction.
    @SuppressLint("RtlHardcoded")
    private fun positionWindow() {
        val attrs = window.attributes
        val panel = !defaultLauncher
        // The screen area left by the status bar, cutout, navigation bar and keyboard, in
        // screen coordinates. The window's y counts from its own origin, found from where
        // it sits now, so the capsule stays inside that area whichever bars it fits.
        val frame = Rect()
        window.decorView.getWindowVisibleDisplayFrame(frame)
        val location = IntArray(2)
        window.decorView.getLocationOnScreen(location)
        val origin = if (window.decorView.isAttachedToWindow) location[1] - attrs.y else 0
        val wanted = resources.displayMetrics.heightPixels * 3 / 10
        val top =
            if (frame.height() <= 0) wanted
            else {
                val minY = frame.top - origin
                wanted.coerceAtMost(frame.bottom - origin - capsuleHeight).coerceAtLeast(minY)
            }
        val gravity =
            if (panel) Gravity.BOTTOM
            else Gravity.TOP or Gravity.RIGHT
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

    override fun onResume() {
        super.onResume()
        model.visible = true
        refreshDefaultLauncher()
    }

    private fun refreshDefaultLauncher() {
        defaultLauncher = isDefaultLauncher()
        if (!defaultLauncher) {
            cancelSpeech()
            model.cancel()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focusLoss?.cancel()
        focused = hasFocus
        if (hasFocus) {
            model.visible = true
            maybeStartListening()
        } else
            // The shade or a system dialog can take focus for a moment; don't drop the
            // words over a blip. Leaving the screen goes through onPause, which stops at once.
            focusLoss = lifecycleScope.launch {
                delay(400)
                if (hasWindowFocus()) return@launch
                model.visible = false
                cancelSpeech()
            }
    }

    private fun maybeStartListening() {
        if (startOnFocus && hasWindowFocus()) {
            startOnFocus = false
            startListening()
        }
    }

    private fun startListening(forceDefault: Boolean = false) {
        if (!hasWindowFocus() || !isDefaultLauncher() || model.state.value.working) return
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
            val language = OnDeviceSpeech.language()
            val installed = OnDeviceSpeech.cached(this, language)
            usingOnDeviceSpeech =
                !forceDefault &&
                    installed != false &&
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
                    ArrayList(speechHints.forRecognizer(usingOnDeviceSpeech)),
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
            if (usingOnDeviceSpeech && installed == null && Build.VERSION.SDK_INT >= 33) {
                partial = "Preparing microphone..."
                supportTimeout = lifecycleScope.launch {
                    delay(1500)
                    if (generation == speechGeneration) startListening(forceDefault = true)
                }
                OnDeviceSpeech.check(this, language) { ready ->
                    if (generation != speechGeneration) return@check
                    if (ready) begin() else startListening(forceDefault = true)
                }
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
        focusLoss?.cancel()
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
            OnDeviceSpeech.remember(this, OnDeviceSpeech.language(), false)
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
        // Android broadcasts this when default apps change; its constant is not in the public SDK.
        private const val HOME_CHANGED = "android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED"

        fun intent(context: Context): Intent =
            Intent(context, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** A reply stays for 2 s plus time to read it, at most 15 s; a failure stays 6 s. */
internal fun readingTime(text: String, failed: Boolean): Long =
    if (failed) 6_000L else (2_000L + 60L * text.length).coerceAtMost(15_000L)
