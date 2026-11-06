package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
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
import android.os.SystemClock
import android.provider.Settings
import android.provider.ContactsContract
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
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
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import com.vkpdeveloper.ftw.storage.FtwRoot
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
    /** The mic button's size while listening, from the voice level. */
    private var level by mutableFloatStateOf(1f)
    private var levelAt = 0L
    /** The last request was spoken, so a question back is answered by voice too. */
    private var spokeLast = false
    /** Listening for an answer to the reply's question, opened without a tap. */
    private var followingUp by mutableStateOf(false)
    private var followedUp: AssistantReply? = null
    private var heardSpeech = false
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
    private var speechHints = AssistantTools.SpeechHints(emptyList(), emptyList())
    private var supportTimeout: Job? = null
    private var focusLoss: Job? = null
    /** What the user asked before connecting their account, offered again once connected. */
    private var askAgain by mutableStateOf("")
    private var steps by mutableStateOf(emptyList<Pair<String, Boolean>>())
    /** Talk mode (N56): replies are spoken and the mic opens again after each one. */
    private var talk by mutableStateOf(false)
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
    /** A request that stopped for Contacts access, sent again once the capsule is back. */
    private var retryOnFocus = ""
    private val contactsPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionTrip = false
            if (granted) {
                retryOnFocus = model.state.value.heard
                lifecycleScope.launch {
                    runCatching { model.speechHints() }.onSuccess { speechHints = it }
                }
            } else status = "Contacts are off. You can allow them in Android settings."
        }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissionTrip = false
            enableAssistant()
        }
    private val overlayPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            permissionTrip = false
            if (Settings.canDrawOverlays(this)) {
                status = ""
                continueSetup()
            } else {
                status = "Allow FTW to display over other apps."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(prefs.appTheme)
        super.onCreate(savedInstanceState)
        // The marker can open this before the rest of the app has run.
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        defaultLauncher = isDefaultLauncher()
        lifecycleScope.launch {
            runCatching { model.speechHints() }.onSuccess { speechHints = it }
        }
        ContextCompat.registerReceiver(
            this,
            homeChanged,
            IntentFilter(AssistantOverlayService.HOME_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        setup = intent.getBooleanExtra(ENABLE, false) || !prefs.assistantEnabled
        startOnFocus = !setup && savedInstanceState == null
        // Opens the way it was last used: someone who types isn't greeted by the mic.
        talk = !setup && intent.getBooleanExtra(TALK, false)
        model.talking = talk
        // Asked before unlock (N57): shown over the lock screen, and answering
        // there only when Settings > AI allows it.
        if (!setup && Build.VERSION.SDK_INT >= 27 && com.vkpdeveloper.ftw.ai.voice.LockScreen.locked(this)) {
            setShowWhenLocked(true)
            if (!com.vkpdeveloper.ftw.ai.voice.VoiceSettings(this).config.answerOnLockScreen) askToUnlock()
        }
        if (startOnFocus && prefs.assistantTyping && !talk) {
            typing = true
            startOnFocus = false
        }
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
                var spoken by remember(state.reply) { mutableStateOf(false) }
                LaunchedEffect(state.speaking) { if (state.speaking) spoken = true }
                LaunchedEffect(state.reply, listening, typing, state.working, touches, askAgain, state.speaking, talk) {
                    val reply = state.reply ?: return@LaunchedEffect
                    if (
                        talk ||
                            listening ||
                            typing ||
                            state.working ||
                            state.speaking ||
                            askAgain.isNotBlank() ||
                            reply.awaitsAnswer() ||
                            reply.link?.waits == true
                    )
                        return@LaunchedEffect
                    // Heard rather than read: a moment after the voice stops is enough.
                    delay(if (spoken) 1500 else closeDelay(reply))
                    if (!model.visible || isFinishing || permissionTrip) return@LaunchedEffect
                    if (reply.goHome)
                        startActivity(
                            Intent(this@AssistantActivity, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        )
                    finish()
                }
                // Asked by voice, answered by voice: the mic reopens after a question,
                // and after every reply in a talk (N56).
                LaunchedEffect(state.reply, state.working, state.speaking, talk) {
                    val reply = state.reply ?: return@LaunchedEffect
                    if (!spokeLast || state.working || state.speaking || listening || typing) return@LaunchedEffect
                    if (followedUp === reply || !(talk || reply.awaitsAnswer())) return@LaunchedEffect
                    followedUp = reply
                    delay(250)
                    startListening(followUp = true)
                }
                if (!setup && defaultLauncher) {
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
                    val answering = listening && followingUp && !finishingSpeech
                    AssistantCapsule(
                        text =
                            when {
                                listening ->
                                    partial.ifBlank {
                                        when {
                                            finishingSpeech -> "Finishing speech..."
                                            followingUp && reply != null -> reply.text
                                            else -> "Listening..."
                                        }
                                    }
                                state.working -> state.progress.ifBlank { "Working..." }
                                status.isNotBlank() -> status
                                askAgain.isNotBlank() -> "Connected. Ask \"$askAgain\" again?"
                                reply != null -> reply.text
                                typing -> TYPE_PROMPT
                                else -> "Tap to speak"
                            },
                        action = action,
                        onLeft = prefs.assistantOnLeft,
                        listening = listening,
                        level = { level },
                        typing = typing,
                        typed = typed,
                        announce = !(listening && partial.isNotBlank()),
                        tall = (idle || answering) && reply != null && status.isBlank(),
                        choices = if (idle || answering) reply?.choices.orEmpty() else emptyList(),
                        plan = if (idle || answering) reply?.plan.orEmpty() else emptyList(),
                        done = if (idle || answering) reply?.done.orEmpty() else emptyList(),
                        onRunPlan = {
                            status = ""
                            model.runPlan(it)
                        },
                        onUndoStep = model::undoStep,
                        actions = if (idle) capsuleActions(reply, state.canRetry) else emptyList(),
                        onAction = {
                            when {
                                state.working -> finish()
                                listening -> if (finishingSpeech) cancelSpeech() else stopListening()
                                typing && typed.isBlank() -> {
                                    prefs.assistantTyping = false
                                    startListening()
                                }
                                typing -> {
                                    status = ""
                                    spokeLast = false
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
                            cancelSpeech()
                            status = ""
                            spokeLast = false
                            model.confirm(it)
                        },
                        onReject = {
                            cancelSpeech()
                            status = ""
                            spokeLast = false
                            model.submit("no")
                        },
                        onTouch = { touches++ },
                        onHeight = ::updateCapsuleHeight,
                    )
                } else
                    FtwSheet(
                        onDismiss = { finish() },
                        title = if (setup) "Turn on assistant" else prefs.chatGptBotName,
                    ) {
                        if (!defaultLauncher) {
                            SheetText("Set FTW as your home app to use the assistant.")
                        } else {
                            SETUP_NOTES.forEach { SheetText(it) }
                            SetupSteps(steps)
                            if (status.isNotBlank()) SheetText(status)
                            else if (steps.firstOrNull()?.second == false)
                                SheetText("Continue opens a list. Find FTW in it and turn it on.")
                        }
                        SolidButton(
                            text = if (defaultLauncher) "Continue" else "Choose home app",
                            modifier = Modifier.padding(top = 12.dp),
                        ) {
                            if (defaultLauncher) continueSetup()
                            else {
                                permissionTrip = true
                                launcherSettings.launch(Intent(Settings.ACTION_HOME_SETTINGS))
                            }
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
        if (status.isNotBlank() && !typing && status !in SETUP_RESULTS)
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
            AssistantLink.ALLOW_CONTACTS ->
                actions += CapsuleAction(AssistantLink.ALLOW_CONTACTS.label) {
                    permissionTrip = true
                    contactsPermission.launch(Manifest.permission.READ_CONTACTS)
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
            AssistantLink.OPEN_IN_CHAT ->
                actions += CapsuleAction(AssistantLink.OPEN_IN_CHAT.label) {
                    handOff(AssistantHandoff.CHAT)
                }
            null -> Unit
        }
        reply?.receiptId?.let { id -> actions += CapsuleAction("Undo") { model.undo(id) } }
        when {
            talk -> actions += CapsuleAction("End talk", ::endTalk)
            reply != null && !reply.failed -> actions += CapsuleAction("Talk", ::startTalk)
        }
        reply?.memorySuggestion?.let { suggestion ->
            actions += CapsuleAction("Remember: ${suggestion.answer.take(40)}") { model.remember(suggestion) }
        }
        if (reply?.failed == true && canRetry) actions += CapsuleAction("Try again") { model.retry() }
        return actions
    }

    private fun handOff(handoff: AssistantHandoff) {
        startActivity(AssistantHandoff.intent(this, handoff))
        finish()
    }

    @RequiresApi(27)
    private fun askToUnlock() {
        startOnFocus = false
        status = com.vkpdeveloper.ftw.ai.voice.LockScreen.UNLOCK_FIRST
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    status = ""
                    startOnFocus = !prefs.assistantTyping || talk
                    maybeStartListening()
                }

                override fun onDismissCancelled() = finish()

                override fun onDismissError() = finish()
            },
        )
    }

    private fun startTalk() {
        talk = true
        model.talking = true
        spokeLast = true
        followedUp = model.state.value.reply
        startListening(followUp = true)
    }

    private fun endTalk() {
        if (!talk) return
        talk = false
        model.talking = false
        model.stopSpeaking()
    }

    private fun startTyping() {
        endTalk()
        cancelSpeech()
        model.stopSpeaking()
        typing = !typing
        prefs.assistantTyping = typing
        status = ""
        askAgain = ""
    }

    /** Long enough to read the reply, longer for TalkBack users who asked for it. */
    private fun closeDelay(reply: AssistantReply): Long {
        // An Undo or Remember chip stays long enough to reach for it.
        val base = readingTime(reply.text, reply.failed).let {
            if (reply.receiptId != null || reply.memorySuggestion != null || reply.done.any { step -> step.receiptId != null }) maxOf(it, 5000) else it
        }
        if (Build.VERSION.SDK_INT < 29) return base
        val accessibility = getSystemService(AccessibilityManager::class.java) ?: return base
        return accessibility
            .getRecommendedTimeoutMillis(base.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT)
            .toLong()
    }

    private fun setupSteps(): List<Pair<String, Boolean>> =
        listOf(
            "Show over other apps" to Settings.canDrawOverlays(this),
            "Microphone" to granted(Manifest.permission.RECORD_AUDIO),
            "Notifications" to
                (Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)),
        )

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    internal fun updateCapsuleHeight(height: Int) {
        capsuleHeight = height
        positionWindow()
    }

    // Match the physical edge used by the draggable overlay, independent of text direction.
    @SuppressLint("RtlHardcoded")
    private fun positionWindow() {
        val attrs = window.attributes
        val panel = setup || !defaultLauncher
        // The screen area left by the status bar, cutout, navigation bar and keyboard, in
        // screen coordinates. The window's y counts from its own origin, found from where
        // it sits now, so the capsule stays inside that area whichever bars it fits.
        val frame = Rect()
        window.decorView.getWindowVisibleDisplayFrame(frame)
        val location = IntArray(2)
        window.decorView.getLocationOnScreen(location)
        val origin = if (window.decorView.isAttachedToWindow) location[1] - attrs.y else 0
        val markerSize = (48 * resources.displayMetrics.density).toInt()
        val wanted =
            (resources.displayMetrics.heightPixels - markerSize * 2).coerceAtLeast(0) *
                prefs.assistantHeightPercent / 100
        val top =
            if (frame.height() <= 0) wanted
            else {
                val minY = frame.top - origin
                wanted.coerceAtMost(frame.bottom - origin - capsuleHeight).coerceAtLeast(minY)
            }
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
                comeBackWhenOverlayAllowed()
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

    // Android doesn't return from the overlay list on its own. Once the switch is on, the
    // overlay permission also lets FTW bring this sheet back from the background.
    private fun comeBackWhenOverlayAllowed() {
        lifecycleScope.launch {
            repeat(120) {
                delay(500)
                if (!permissionTrip) return@launch
                if (Settings.canDrawOverlays(this@AssistantActivity)) {
                    startActivity(intent(this@AssistantActivity))
                    return@launch
                }
            }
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
            status = if (started) ASSISTANT_ON else MARKER_FAILED
        }
    }

    override fun onResume() {
        super.onResume()
        model.visible = true
        AssistantOverlayService.setSessionVisible(this, true)
        refreshDefaultLauncher()
        steps = setupSteps()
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
        focusLoss?.cancel()
        if (hasFocus) {
            model.visible = true
            if (retryOnFocus.isNotBlank()) {
                val text = retryOnFocus
                retryOnFocus = ""
                startOnFocus = false
                model.submit(text)
            }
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

    private fun startListening(forceDefault: Boolean = false, followUp: Boolean = false) {
        if (!hasWindowFocus() || !isDefaultLauncher() || setup || model.state.value.working) return
        model.stopSpeaking()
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
        // A retry on the default recognizer is still the same follow-up.
        if (!forceDefault) {
            speechEndNotified = false
            followingUp = followUp
        }
        status = ""
        partial = ""
        typing = false
        try {
            val generation = speechGeneration
            // The first language picked in Settings > AI > Languages (N60), else the phone's.
            val language = com.vkpdeveloper.ftw.ai.voice.VoiceLanguages.main(this)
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
                    .let { com.vkpdeveloper.ftw.ai.voice.VoiceLanguages.addTo(it, this) }
            if (Build.VERSION.SDK_INT >= 33)
                request.putStringArrayListExtra(
                    RecognizerIntent.EXTRA_BIASING_STRINGS,
                    ArrayList(speechHints.forRecognizer(usingOnDeviceSpeech)),
                )
            fun begin() {
                supportTimeout?.cancel()
                if (generation != speechGeneration || !hasWindowFocus()) return
                partial = ""
                heardSpeech = false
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
                    // A follow-up nobody answers closes quietly and leaves the question up.
                    if (followingUp) {
                        delay(6000)
                        if (!heardSpeech) {
                            cancelSpeech()
                            endTalk()
                            return@launch
                        }
                        delay(14_000)
                    } else delay(20_000)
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
        level = 1f
        speechTimeout?.cancel()
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    override fun onPause() {
        focusLoss?.cancel()
        AssistantOverlayService.setSessionVisible(this, false)
        model.visible = false
        cancelSpeech()
        endTalk()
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
        endTalk()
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

    override fun onBeginningOfSpeech() {
        heardSpeech = true
    }

    // About 15 updates a second; quiet levels (some recognizers report noise) stay still.
    override fun onRmsChanged(rmsdB: Float) {
        if (!acceptingSpeech) return
        val now = SystemClock.uptimeMillis()
        if (now - levelAt < 66) return
        levelAt = now
        level = 1f + ((rmsdB - 2f) / 8f).coerceIn(0f, 1f) * 0.15f
    }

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
        if (partial.isNotBlank()) heardSpeech = true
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
        // Silence ends a talk; the last reply stays until it closes.
        if (text.isBlank() && talk) {
            endTalk()
            return
        }
        status = if (text.isBlank()) "Didn't catch that. Please try again." else ""
        if (text.isNotBlank() && model.visible) {
            spokeLast = true
            model.submit(text, alternatives.drop(1))
        }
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
            OnDeviceSpeech.remember(this, com.vkpdeveloper.ftw.ai.voice.VoiceLanguages.main(this), false)
            startListening(forceDefault = true)
            partial = "Please speak again. Using your default speech service."
            return
        }
        val quietFollowUp =
            followingUp && !heardSpeech &&
                error in listOf(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH)
        cancelSpeech()
        // Silence ends a talk too; the last reply stays until it closes.
        endTalk()
        if (quietFollowUp) return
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
        private const val TALK = "talk"

        /** What turning it on means, shown before the first use. */
        private const val ASSISTANT_ON = "Assistant on. Tap the mic or use the floating button."
        private const val MARKER_FAILED = "Couldn't show the marker. Check Display over other apps access."
        /** Setup outcomes, not speech problems: typing is no way around them. */
        private val SETUP_RESULTS = setOf(ASSISTANT_ON, MARKER_FAILED, com.vkpdeveloper.ftw.ai.voice.LockScreen.UNLOCK_FIRST)

        private val SETUP_NOTES = listOf(
            "Today's requests stay on this phone until 6 AM so follow-ups work.",
            "Useful facts you say may be saved to memory. You can see and remove them in Chat.",
        )

        fun intent(context: Context, enable: Boolean = false, talk: Boolean = false): Intent =
            Intent(context, AssistantActivity::class.java)
                .putExtra(ENABLE, enable)
                .putExtra(TALK, talk)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** A question, a choice or a plan keeps the capsule open for the answer. */
internal fun AssistantReply.awaitsAnswer() =
    choices.isNotEmpty() || plan.isNotEmpty() || text.endsWith("?") || text.endsWith("؟")

/** A reply stays for 2 s plus time to read it, at most 15 s; a failure stays 6 s. */
internal fun readingTime(text: String, failed: Boolean): Long =
    if (failed) 6_000L else (2_000L + 60L * text.length).coerceAtMost(15_000L)

/** The permissions the assistant needs, numbered, each ticked once granted. */
@Composable
private fun SetupSteps(steps: List<Pair<String, Boolean>>) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        steps.forEachIndexed { index, (label, done) ->
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(28.dp)) {
                    if (done)
                        Icon(
                            painterResource(R.drawable.ic_hi_check_circle),
                            contentDescription = "Done",
                            tint = FtwTheme.colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    else FtwText("${index + 1}", color = dimColor())
                }
                FtwText(label, color = if (done) dimColor() else FtwTheme.colors.primary)
            }
        }
    }
}
