package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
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
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.compose.runtime.withFrameNanos
import androidx.core.view.WindowCompat
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.assistant.AssistantLoop.Phase
import com.vkpdeveloper.ftw.assistant.AssistantLoop.PhoneCall
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.HeadsetCalls
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.compose.foundation.isSystemInDarkTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class AssistantActivity : AppCompatActivity(), AssistantLoop.Bar {
    private val model: AssistantViewModel by viewModels()
    private val prefs by lazy { Prefs(this) }
    private val botName by lazy { ChatGptPersona.fromPrefs(prefs).botName }
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val accessibility by lazy { getSystemService(AccessibilityManager::class.java) }
    private val telephony by lazy { getSystemService(TelephonyManager::class.java) }
    private lateinit var ear: PhoneEar
    private lateinit var voice: PhoneVoice
    private lateinit var loop: AssistantLoop
    /** Keeps music paused through a whole exchange; see [holdSound]. */
    private val sound by lazy { TransientFocus(this, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) }
    private var typed by mutableStateOf("")
    /** Opened over home's own page: the bar starts as the dock ([face]) and goes back to it. */
    private var overHome = false
    private var face: DockFace? = null
    /** False until the first frame, and again once closing starts. */
    private var shown by mutableStateOf(false)
    /** The window has reached the screen (its enter transition is done). */
    private var onScreen by mutableStateOf(false)
    private var closing = false
    private var closeJob: Job? = null
    private var expanding by mutableStateOf(false)
    private var chatOpened = false
    /** Closed by the user over home, or after a reply that goes home. */
    private var homeAfter = false
    private var permissionTrip = false
    private var enableCapability: EnableCapability? = null
    private var startOnFocus = false
    override var hints = AssistantTools.SpeechHints(emptyList(), emptyList())
        private set
    private var focusLoss: Job? = null
    /** What the user asked before connecting their account, offered again once connected. */
    private var askAgain by mutableStateOf("")
    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionTrip = false
            loop.notify(if (granted) "" else "Microphone access is needed to speak. You can type instead.")
            if (granted) startOnFocus = true
        }

    // Same text size as the rest of ftw, so the bar matches the dock to the pixel. Only the
    // text size: a copy of the whole configuration would keep the old width after a rotation,
    // which this activity handles itself so the talk isn't cut off.
    override fun attachBaseContext(context: Context) {
        applyOverrideConfiguration(
            Configuration().apply { fontScale = context.resources.configuration.fontScale * Prefs(context).textSizeScale }
        )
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
            finishAndRemoveTask()
            return
        }
        // Android keeps a bar the gesture opened apart from one a button opened, and would show both.
        current?.takeIf { isOpen }?.let {
            it.reopen()
            finishAndRemoveTask()
            return
        }
        // Only the voice session brings the screen along, so what is there is from an earlier talk.
        if (!intent.hasExtra(EXTRA_OVER_HOME)) ScreenContext.latest.value = null
        // This can open before the rest of the app has run.
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        FtwStyleController.init(prefs)
        // So the first listen finds the on-device speech check already done.
        OnDeviceSpeech.warm(this)
        lifecycleScope.launch {
            runCatching { model.speechHints() }.onSuccess { hints = it }
        }
        ear = PhoneEar(this, lifecycleScope)
        voice = PhoneVoice(this, onTakenOver = { loop.away() }, phoneOnly = { !AiGate.cloudAllowed(this) })
        loop = AssistantLoop(ear, voice, model, this, lifecycleScope)
        model.loop = loop
        quietForCalls()
        startOnFocus = savedInstanceState == null
        // The voice session decides from the screen; the other entries have only this guess.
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
            // Glass follows the system's light or dark, as its surfaces do.
            FtwTheme(darkTheme = if (isGlass) isSystemInDarkTheme() else true) {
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
                    val reply = state.reply
                    val phase = loop.phase
                    val notice = loop.notice
                    val typing = phase == Phase.TYPING
                    val hearing = phase == Phase.OPENING || phase == Phase.LISTENING || phase == Phase.FINISHING
                    // A question stays up with its buttons while the microphone waits for the answer.
                    val question = reply != null && (reply.question || reply.choices.isNotEmpty())
                    val open = !state.working && !typing
                    val cardText =
                        when {
                            state.working -> state.progress
                            notice.isNotBlank() && !question -> notice
                            askAgain.isNotBlank() -> "Connected. Ask \"$askAgain\" again?"
                            reply != null && (!hearing || question) -> reply.text
                            else -> ""
                        }
                    val choices = if (open) reply?.choices.orEmpty() else emptyList()
                    val canChat = open && reply != null && !reply.failed && notice.isBlank() &&
                        state.heard.isNotBlank() && state.connected && prefs.chatGptEnabled &&
                        AiGate.cloudAllowed(this@AssistantActivity)
                    val card =
                        if (cardText.isBlank()) null
                        else BarCard(
                            heard = when {
                                notice.isNotBlank() -> if (question) notice else ""
                                askAgain.isNotBlank() -> ""
                                else -> state.heard
                            },
                            text = cardText,
                            // With TalkBack on, the answer is read out once, not by two voices at a time.
                            announce = !state.working && !(screenReader && loop.readOut && notice.isBlank()),
                            choices = choices,
                            actions = when {
                                loop.announcing -> listOf(CapsuleAction("Cancel") { loop.callOff(model::callOff) })
                                open -> capsuleActions(reply, state.canRetry)
                                else -> emptyList()
                            },
                            canChat = canChat,
                            // Cancel is a way out, not what the bar is proposing.
                            leads = !loop.announcing && !canChat && choices.isEmpty(),
                        )
                    val mode = when {
                        typing -> BarMode.TYPING
                        phase == Phase.LISTENING -> BarMode.LISTENING
                        // Until a finger on Cancel lifts, or the button would go from under it.
                        phase == Phase.SPEAKING || loop.announcing -> BarMode.SPEAKING
                        phase == Phase.FINISHING || state.working -> BarMode.THINKING
                        phase == Phase.OPENING -> BarMode.OPENING
                        else -> BarMode.IDLE
                    }
                    // Nobody touches the phone while talking, and the bar closes when the screen goes off.
                    val view = LocalView.current
                    SideEffect { view.keepScreenOn = mode != BarMode.IDLE && mode != BarMode.TYPING }
                    AssistantBar(
                        face = face,
                        shown = shown,
                        mode = mode,
                        heard = if (hearing) loop.partial else state.heard,
                        placeholder = seeing?.let { "Ask about ${it.appLabel}" } ?: "Ask $botName",
                        level = { loop.level },
                        typed = typed,
                        card = card,
                        seeing = seeing?.appLabel,
                        expanding = expanding,
                        // Only while typing: the microphone when the field is empty, otherwise send.
                        onAction = {
                            if (typed.isBlank()) startListening()
                            else {
                                askAgain = ""
                                loop.send(typed)
                                typed = ""
                            }
                        },
                        onMic = { if (hearing) loop.finish() else startListening() },
                        onClose = { if (!expanding) close() },
                        onTyping = ::startTyping,
                        onTyped = { typed = it.take(2000) },
                        onConfirm = { id -> loop.tap { model.confirm(id) } },
                        onReject = { loop.tap { model.submit("no") } },
                        onExpand = { loop.tap { expanding = true } },
                        onExpanded = { openChat(state.heard, reply?.kept.orEmpty()) },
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
                    loop.tap { model.submit(text) }
                }
            )
        if (loop.notice.isNotBlank())
            return listOf(CapsuleAction("Speak again", ::startListening), CapsuleAction("Type instead", ::startTyping))
        val actions = mutableListOf<CapsuleAction>()
        reply?.blocked?.let { blocked ->
            // Beside a question about something else, "Turn on" alone doesn't say what.
            val label = if (reply.question) "Turn on ${blocked.label.replaceFirstChar(Char::lowercase)}" else "Turn on"
            actions += CapsuleAction(label) {
                loop.quiet()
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
            actions += CapsuleAction("Remember: ${suggestion.answer.take(40)}") {
                loop.tap { model.remember(suggestion) }
            }
        }
        reply?.sources?.forEach { url ->
            actions += CapsuleAction(WebSearch.domain(url)) {
                runCatching { openUrl(url) }
                finish()
            }
        }
        if (reply?.failed == true && canRetry) actions += CapsuleAction("Try again") { loop.tap(model::retry) }
        return actions
    }

    private fun handOff(handoff: AssistantHandoff) {
        startActivity(AssistantHandoff.intent(this, handoff))
        finish()
    }

    /** Tapping the pill. While listening, the words heard so far stay in the field to edit. */
    private fun startTyping() {
        val heard = loop.type()
        if (heard.isNotBlank()) typed = heard
        askAgain = ""
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        onScreen = true
    }

    override fun onResume() {
        super.onResume()
        if (closing) return
        model.visible = true
        maybeStartListening()
    }

    override fun onStart() {
        super.onStart()
        current = this
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        reopen()
    }

    /** Asked for again while it is already open: it listens again, still over the same screen. */
    private fun reopen() {
        if (isFinishing) return
        // Even halfway through going away.
        closeJob?.cancel()
        closing = false
        homeAfter = false
        shown = true
        startOnFocus = true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) loop.touched()
        val taken = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) loop.lifted()
        return taken
    }

    override val visible get() = model.visible

    override val call: PhoneCall
        get() {
            val state = callState()
            return when {
                audio.mode == AudioManager.MODE_RINGTONE || state == TelephonyManager.CALL_STATE_RINGING -> PhoneCall.RINGING
                HeadsetCalls.calling(audio.mode) || state == TelephonyManager.CALL_STATE_OFFHOOK -> PhoneCall.TALKING
                else -> PhoneCall.NONE
            }
        }

    /** A phone on silent rings without the sound ever changing, so [audio] alone doesn't tell. */
    @SuppressLint("MissingPermission") // Asked for first where it is needed.
    @Suppress("DEPRECATION")
    private fun callState(): Int =
        if (
            Build.VERSION.SDK_INT >= 31 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) !=
                    PackageManager.PERMISSION_GRANTED
        ) TelephonyManager.CALL_STATE_IDLE
        else telephony?.callState ?: TelephonyManager.CALL_STATE_IDLE

    override val speakAnswers get() = prefs.assistantSpeakAnswers

    override fun onSpeechEnd() {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    override fun onAnswer() {
        if (!model.visible) return
        window.decorView.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    override fun holdSound(on: Boolean) {
        if (on) sound.take() else sound.give()
    }

    override val screenReader get() = accessibility.isTouchExplorationEnabled

    override fun allow(ms: Long): Long =
        if (Build.VERSION.SDK_INT < 29) ms
        else accessibility.getRecommendedTimeoutMillis(ms.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT).toLong()

    /** A call that only shows as a banner takes neither the screen nor the focus. */
    private fun quietForCalls() {
        val stop = if (Build.VERSION.SDK_INT >= 31) watchSound() else watchPhone()
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = stop()
        })
    }

    @RequiresApi(31)
    private fun watchSound(): () -> Unit {
        val listener = AudioManager.OnModeChangedListener { if (HeadsetCalls.calling(it)) loop.away() }
        audio.addOnModeChangedListener(mainExecutor, listener)
        return { audio.removeOnModeChangedListener(listener) }
    }

    /** Before Android 12 the sound can't be watched, but the phone app can, and without asking. */
    @Suppress("DEPRECATION")
    private fun watchPhone(): () -> Unit {
        val listener = object : PhoneStateListener() {
            // It is told the state it starts in as well. Asked during a call, the bar still listens.
            private var last = callState()

            @Deprecated("Deprecated in Java")
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                if (state != last && state != TelephonyManager.CALL_STATE_IDLE) loop.away()
                last = state
            }
        }
        telephony?.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
        return { telephony?.listen(listener, PhoneStateListener.LISTEN_NONE) }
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
                loop.away()
            }
    }

    private fun maybeStartListening() {
        if (startOnFocus && hasWindowFocus() && !closing) {
            startOnFocus = false
            startListening()
        }
    }

    private fun startListening() {
        if (!hasWindowFocus()) return
        // Nothing on this phone turns speech into words, and asking for the microphone won't change that.
        if (!ear.canListen) return startTyping()
        askAgain = ""
        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            loop.quiet()
            permissionTrip = true
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        loop.listen()
    }

    override fun onPause() {
        focusLoss?.cancel()
        model.visible = false
        loop.away()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (current === this) current = null
        // A grant from the bar's "Turn on" comes back here, so leaving for it keeps the bar.
        if (!permissionTrip && !PermissionFlowGuard.isActive && !isChangingConfigurations && !isFinishing) {
            finishNow()
        }
    }

    /**
     * The user closing the bar (back, a tap off it, its close button), or the
     * talk being over. It lands on home when it was opened over home, or the
     * reply said so.
     */
    override fun close() {
        if (isFinishing || closing) return
        // Not when covered: home would come up over the app or the call it just opened.
        homeAfter = model.visible && (overHome || model.state.value.reply?.goHome == true)
        finish()
    }

    /** Closes the way it opened: back into the dock over home, down off the screen over an app. */
    override fun finish() {
        if (isFinishing || closing) return
        closing = true
        model.visible = false
        loop.quiet()
        // A question keeps its session until the bar is really gone: it may be asked for again.
        if (model.working) model.cancel()
        if (!shown) return finishNow()
        shown = false
        closeJob = lifecycleScope.launch {
            delay(CLOSE_MS)
            finishNow()
        }
    }

    @Suppress("DEPRECATION")
    private fun finishNow(fade: Boolean = false) {
        if (isFinishing) return
        closing = true
        model.visible = false
        loop.quiet()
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
        if (::loop.isInitialized) {
            loop.quiet()
            voice.release()
            if (model.loop === loop) model.loop = null
        }
        // However it ended, the dock must come back.
        if (isFinishing) DockHandoff.barOverDock.value = false
        super.onDestroy()
    }

    companion object {
        private const val CLOSE_MS = 260L
        internal const val EXTRA_OVER_HOME = "com.vkpdeveloper.ftw.assistant.OVER_HOME"
        @SuppressLint("StaticFieldLeak") // Only while it is on the screen.
        private var current: AssistantActivity? = null

        /** On the screen, and not on its way out for good. */
        val isOpen get() = current?.isFinishing == false

        fun intent(context: Context): Intent =
            Intent(context, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
