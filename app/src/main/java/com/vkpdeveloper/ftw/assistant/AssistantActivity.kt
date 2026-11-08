package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.ai.WebSearch
import com.vkpdeveloper.ftw.helper.openUrl
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.core.view.WindowCompat
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

class AssistantActivity : AppCompatActivity(), RecognitionListener {
    private val model: AssistantViewModel by viewModels()
    private val prefs by lazy { Prefs(this) }
    private var recognizer: SpeechRecognizer? = null
    private var listening by mutableStateOf(false)
    private var finishingSpeech by mutableStateOf(false)
    private var status by mutableStateOf("")
    private var partial by mutableStateOf("")
    /** Only what the voice said so far; [partial] also carries notices. */
    private var spoken = ""
    private var typed by mutableStateOf("")
    private var typing by mutableStateOf(false)
    /** Opened over home's own page: the bar starts as the dock ([face]) and goes back to it. */
    private var overHome = false
    private var face: DockFace? = null
    /** False until the first frame, and again once closing starts. */
    private var shown by mutableStateOf(false)
    /** The window has reached the screen (its enter transition is done). */
    private var onScreen by mutableStateOf(false)
    private var closing = false
    private var expanding by mutableStateOf(false)
    private var chatOpened = false
    /** Closed by the user over home, or after a reply that goes home. */
    private var homeAfter = false
    /** The voice's loudness, 0 to 1, for the waveform and glow. */
    private var level by mutableFloatStateOf(0f)
    private var permissionTrip = false
    private var enableCapability: EnableCapability? = null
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
    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionTrip = false
            microphoneAsked = true
            status =
                if (granted) "" else "Microphone access is needed to speak. You can type instead."
            if (granted) startOnFocus = true
        }

    // Same text size as the rest of ftw, so the bar matches the dock to the pixel.
    override fun attachBaseContext(context: Context) {
        applyOverrideConfiguration(Configuration(context.resources.configuration).apply { fontScale = Prefs(context).textSizeScale })
        super.attachBaseContext(context)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        super.onCreate(savedInstanceState)
        // The system's own open animation would play first and hide the bar's
        // morph out of the dock; the bar is the only motion.
        if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        else overridePendingTransition(0, 0)
        if (!AiGate.isOn(this)) {
            finish()
            return
        }
        // This can open before the rest of the app has run.
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        // So the first listen finds the on-device speech check already done.
        OnDeviceSpeech.warm(this)
        lifecycleScope.launch {
            runCatching { model.speechHints() }.onSuccess { speechHints = it }
        }
        startOnFocus = savedInstanceState == null
        // The voice session decides from the screen; the ASSIST entry has only this guess.
        overHome = intent.getBooleanExtra(EXTRA_OVER_HOME, DockHandoff.homeWasInFront())
        face = if (overHome) DockHandoff.face else null
        if (savedInstanceState == null) {
            Analytics.use(this, Analytics.Feature.ASSISTANT, if (overHome) Analytics.Source.HOME else Analytics.Source.OVER_APPS)
        }
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        setContent {
            // Home is always drawn dark, and the bar looks the same over every app.
            FtwTheme(darkTheme = true) {
                CapabilityEnabler(prefs) { enable ->
                    ToastHost()
                    val state by model.state.collectAsStateWithLifecycle()
                    val seeing by ScreenContext.latest.collectAsState()
                    BackHandler { if (!expanding) close() }
                    LaunchedEffect(Unit) {
                        // The window can reach the screen a few frames after it first draws;
                        // a morph started before then would already be over when it shows.
                        withTimeoutOrNull(600) { snapshotFlow { onScreen }.first { it } }
                        // Drawn as the dock and on screen: only now may the dock hide.
                        withFrameNanos {}
                        if (face != null) DockHandoff.barOverDock.value = true
                        withFrameNanos {}
                        shown = true
                    }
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
                    val reply = state.reply
                    val idle = !listening && !state.working && !typing
                    val cardText =
                        when {
                            state.working -> state.progress
                            status.isNotBlank() -> status
                            askAgain.isNotBlank() -> "Connected. Ask \"$askAgain\" again?"
                            reply != null && !listening -> reply.text
                            else -> ""
                        }
                    val card =
                        if (cardText.isBlank()) null
                        else BarCard(
                            heard = if (status.isBlank() && askAgain.isBlank()) state.heard else "",
                            text = cardText,
                            announce = !state.working,
                            choices = if (idle) reply?.choices.orEmpty() else emptyList(),
                            actions = if (idle) capsuleActions(reply, state.canRetry) else emptyList(),
                            canChat = idle && reply != null && !reply.failed && status.isBlank() &&
                                state.heard.isNotBlank() && state.connected && prefs.chatGptEnabled &&
                                AiGate.cloudAllowed(this@AssistantActivity),
                        )
                    AssistantBar(
                        face = face,
                        shown = shown,
                        mode = when {
                            typing -> BarMode.TYPING
                            listening -> BarMode.LISTENING
                            state.working -> BarMode.THINKING
                            else -> BarMode.IDLE
                        },
                        pillText = when {
                            listening -> partial.ifBlank { if (finishingSpeech) "Finishing..." else "Listening..." }
                            state.working -> if (state.progress.isBlank()) "Thinking..." else ""
                            else -> ""
                        },
                        placeholder = seeing?.let { "Ask about ${it.appLabel}" } ?: "Ask ftw",
                        level = level,
                        typed = typed,
                        card = card,
                        seeing = seeing?.appLabel,
                        expanding = expanding,
                        // Only while typing: the microphone when the field is empty, otherwise send.
                        onAction = {
                            if (typed.isBlank()) startListening()
                            else {
                                status = ""
                                model.submit(typed)
                                typed = ""
                                typing = false
                            }
                        },
                        onClose = { if (!expanding) close() },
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
                        onExpand = {
                            cancelSpeech()
                            expanding = true
                        },
                        onExpanded = { openChat(state.heard, reply?.text.orEmpty()) },
                    )
                    // Back from granting it: the same request runs again (C04).
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.resumeBlocked() }
                    SideEffect { enableCapability = enable }
                }
            }
        }
    }

    /**
     * The card has grown over the screen: the chat opens under it and the card
     * fades. Both happen in one transition. Removing this task a moment after
     * home is in front makes OxygenOS slide into its recents screen.
     */
    private fun openChat(question: String, answer: String) {
        if (chatOpened || isFinishing) return
        chatOpened = true
        startActivity(AssistantHandoff.chatIntent(this, question, answer))
        finishNow(fade = true)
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
        reply?.blocked?.let { blocked ->
            actions += CapsuleAction("Turn on") {
                enableCapability?.invoke(blocked.capability, blocked.why)
            }
        }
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

    /** Tapping the pill. While listening, the words heard so far stay in the field to edit. */
    private fun startTyping() {
        if (listening && spoken.isNotBlank()) typed = spoken
        cancelSpeech()
        typing = true
        status = ""
        askAgain = ""
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        onScreen = true
    }

    override fun onResume() {
        super.onResume()
        model.visible = true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focusLoss?.cancel()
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
        if (!hasWindowFocus() || model.state.value.working) return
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
        spoken = ""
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
                    else PhoneRecognizer.component(this)
                        // Straight to the phone's recognizer, not through FTW's forwarding one.
                        ?.let { SpeechRecognizer.createSpeechRecognizer(this, it) }
                        ?: SpeechRecognizer.createSpeechRecognizer(this))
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

                                override fun onRmsChanged(rmsdB: Float) {
                                    if (generation == speechGeneration)
                                        this@AssistantActivity.onRmsChanged(rmsdB)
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
        level = 0f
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
        // A grant from the bar's "Turn on" comes back here, so leaving for it keeps the bar.
        if (!permissionTrip && !PermissionFlowGuard.isActive && !isChangingConfigurations && !isFinishing) {
            finishNow()
        }
    }

    /**
     * The user closing the bar (back, a tap off it, its close button). It
     * lands on home when it was opened over home, or the reply said so.
     */
    private fun close() {
        if (isFinishing || closing) return
        homeAfter = overHome || model.state.value.reply?.goHome == true
        finish()
    }

    /** Closes the way it opened: back into the dock over home, down off the screen over an app. */
    override fun finish() {
        if (isFinishing || closing) return
        closing = true
        model.visible = false
        cancelSpeech()
        model.cancel()
        if (!shown) return finishNow()
        shown = false
        lifecycleScope.launch {
            delay(CLOSE_MS)
            finishNow()
        }
    }

    @Suppress("DEPRECATION")
    private fun finishNow(fade: Boolean = false) {
        if (isFinishing) return
        closing = true
        model.visible = false
        cancelSpeech()
        model.cancel()
        DockHandoff.barOverDock.value = false
        // Bring home to the front ourselves. On some phones the system's recents
        // screen, which the corner swipe passes through, is left under the bar,
        // and closing would show it instead of home.
        if (homeAfter && !chatOpened)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        // This translucent activity owns a separate, temporary task. Leaving the empty
        // task behind can expose the system task switcher when the bar disappears.
        if (isTaskRoot) super.finishAndRemoveTask() else super.finish()
        overridePendingTransition(0, if (fade) android.R.anim.fade_out else 0)
    }

    override fun onDestroy() {
        cancelSpeech()
        // However it ended, the dock must come back.
        if (isFinishing) DockHandoff.barOverDock.value = false
        super.onDestroy()
    }

    override fun onReadyForSpeech(params: Bundle?) = Unit

    override fun onBeginningOfSpeech() = Unit

    override fun onRmsChanged(rmsdB: Float) {
        // Recognizers report roughly -2 (silence) to 10 dB.
        if (acceptingSpeech) level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
    }

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() {
        if (acceptingSpeech) awaitSpeechResult()
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onPartialResults(partialResults: Bundle?) {
        if (acceptingSpeech) {
            spoken =
                partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
            partial = spoken
        }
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
        if (text.isNotBlank() && model.visible) model.submit(text, alternatives.drop(1), voice = true)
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
        private const val CLOSE_MS = 260L
        internal const val EXTRA_OVER_HOME = "com.vkpdeveloper.ftw.assistant.OVER_HOME"

        fun intent(context: Context): Intent =
            Intent(context, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
