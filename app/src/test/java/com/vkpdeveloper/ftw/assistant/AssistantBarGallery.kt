package com.vkpdeveloper.ftw.assistant

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFont
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Draws every state of the bar to a PNG, off device, to look at by eye. Runs
 * only when ASSISTANT_SHOTS names a folder:
 * `ASSISTANT_SHOTS=/tmp/shots ./gradlew :app:testFullDebugUnitTest --tests '*AssistantBarGallery*' --rerun`
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantBarGallery(private val shot: Shot) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun draw() {
        val folder = System.getenv("ASSISTANT_SHOTS")
        assumeTrue(folder != null)
        RuntimeEnvironment.setQualifiers(shot.screen)
        RuntimeEnvironment.setFontScale(shot.fontScale)
        FtwStyleController.select(Prefs(RuntimeEnvironment.getApplication()), if (shot.glass) FtwStyle.GLASS else FtwStyle.PAPER)
        FtwFontController.select(Prefs(RuntimeEnvironment.getApplication()), shot.font)
        compose.mainClock.autoAdvance = false
        lateinit var view: View
        var shown by mutableStateOf(shot.moment != Moment.OPENING)
        var expanding by mutableStateOf(false)
        compose.setContent {
            view = LocalView.current
            FtwTheme(darkTheme = shot.dark) {
                CompositionLocalProvider(LocalLayoutDirection provides if (shot.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Box(Modifier.fillMaxSize().background(if (shot.overHome) Color.Black else Color.White)) {
                        if (!shot.overHome) BusyApp()
                        shot.state.Bar(shot.overHome, shown, expanding)
                        shot.bars?.Drawn()
                    }
                }
            }
        }
        shot.bars?.let { bars -> compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, bars.insets(view.resources.displayMetrics.density)) } }
        compose.mainClock.advanceTimeBy(1_500)
        if (shot.moment != Moment.SETTLED) {
            if (shot.moment == Moment.OPENING) shown = true else expanding = true
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(shot.after)
            compose.waitForIdle()
        }
        // captureToImage waits for a window redraw Robolectric never sends. Copied through
        // the hardware renderer, as a software canvas has no layers for the fades to work in.
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val copy = CountDownLatch(1)
        compose.runOnUiThread {
            PixelCopy.request((view.context as Activity).window, image, { copy.countDown() }, Handler(Looper.getMainLooper()))
            shadowOf(Looper.getMainLooper()).idle()
        }
        check(copy.await(5, TimeUnit.SECONDS))
        File(folder, "${shot.name}.png").apply { parentFile?.mkdirs() }
            .outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A bright page of text: the hardest thing to stay readable over. */
    @androidx.compose.runtime.Composable
    private fun BusyApp() = Column(Modifier.padding(16.dp)) {
        repeat(40) { Text("Bright app text behind the bar, line $it, lorem ipsum dolor sit amet", color = Color(0xFF202124), fontSize = 15.sp) }
    }

    /** The system's bars and keyboard, in dp, drawn as plain grey where they would be. */
    enum class Bars(private val status: Int, private val navigation: Int, private val keyboard: Int = 0) {
        GESTURES(32, 24),
        BUTTONS(32, 48),
        KEYBOARD(32, 24, 330),
        LOW_KEYBOARD(24, 24, 200),
        ;

        fun insets(density: Float): WindowInsetsCompat {
            fun px(dp: Int) = (dp * density).toInt()
            return WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(status), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(navigation)))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(keyboard)))
                .build()
        }

        @androidx.compose.runtime.Composable
        fun Drawn() = Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(status.dp).background(Color.Gray.copy(alpha = 0.5f)))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(maxOf(navigation, keyboard).dp).background(Color.Gray.copy(alpha = 0.5f)))
        }
    }

    enum class Moment { SETTLED, OPENING, EXPANDING }

    data class Shot(
        val state: State,
        val screen: String = PHONE,
        val dark: Boolean = true,
        val glass: Boolean = false,
        val overHome: Boolean = false,
        val fontScale: Float = 1f,
        val rtl: Boolean = false,
        val font: FtwFont = FtwFont.SYSTEM,
        val bars: Bars? = null,
        /** Caught [after] this many ms into opening from the dock, or into turning into the chat. */
        val moment: Moment = Moment.SETTLED,
        val after: Long = 0,
        val tag: String = "",
    ) {
        val name = listOf(state.name.lowercase(), tag).filter { it.isNotEmpty() }.joinToString("-")
        override fun toString() = name
    }

    enum class State(
        private val mode: BarMode,
        private val pill: String = "",
        private val typed: String = "",
        private val card: BarCard? = null,
        private val seeing: String? = null,
        private val voice: Float = 0.7f,
        private val heard: String = "",
    ) {
        IDLE(BarMode.IDLE, seeing = "Chrome"),
        OPENING(BarMode.OPENING, seeing = "Chrome"),
        LISTENING(BarMode.LISTENING),
        SILENCE(BarMode.LISTENING, voice = 0f),
        LOUD(BarMode.LISTENING, voice = 1f),
        WORDS(BarMode.LISTENING, pill = "what's the weather like"),
        LONG_WORDS(BarMode.LISTENING, pill = LONG_SPEECH),
        THINKING(BarMode.THINKING, heard = "what's the weather like"),
        STATUS(BarMode.THINKING, card = card("how much did I spend this week", "Checking your spending…", announce = false)),
        STREAMING(BarMode.THINKING, card = card("tell me about the monsoon", LONG_ANSWER.take(240), announce = false)),
        SHORT(BarMode.IDLE, card = card("what's the weather like", "It's 24° and clear in Pune.", canChat = true)),
        LONG(BarMode.IDLE, card = card("tell me about the monsoon", LONG_ANSWER, canChat = true, actions = listOf("wikipedia.org", "imd.gov.in"))),
        SPEAKING(BarMode.SPEAKING, card = card("what's the weather like", "It's 24° and clear in Pune.")),
        CONFIRM(BarMode.LISTENING, card = CALL_MOM),
        CONFIRM_IDLE(BarMode.IDLE, card = CALL_MOM),
        CONFIRM_LONG(BarMode.LISTENING, pill = "yes please go ahead", card = card(
            "send a message to venkatanarasimharajuvaripeta",
            "WhatsApp to Venkatanarasimharajuvaripeta Subramaniam (Work, Hyderabad office): \"Running late, start without me and I'll join from the car\"",
            choices = listOf(AssistantChoice("a", "Open WhatsApp Business", "Mobile ··4821")),
        )),
        NEEDS_ACCESS(BarMode.LISTENING, card = card(
            "call mom",
            "I need phone access to call Mom for you. Do you want me to open the dialer instead?",
            choices = listOf(AssistantChoice("a", "Open dialer", "Mobile ··3210")),
            actions = listOf("Turn on phone access"),
        )),
        CHOICES(BarMode.LISTENING, card = card("call mom", "Call which Mom?", choices = listOf(
            AssistantChoice("a", "Mom ❤️", "Mobile ··1234"),
            AssistantChoice("b", "Mom Office", "Work ··9876"),
            AssistantChoice("c", "Venkatanarasimharajuvaripeta Subramaniam's Mom", "Home ··5511"),
        ))),
        MANY_CHOICES(BarMode.IDLE, card = card("open google", "Open which app?", choices = (1..9).map {
            AssistantChoice("$it", "Google App Number $it", if (it % 2 == 0) "work" else "")
        })),
        UNHEARD(BarMode.IDLE, card = card("", "Didn't catch that.", actions = listOf("Speak again", "Type instead"))),
        PERMISSION(BarMode.IDLE, card = card("call mom", "Allow Contacts access so I can find mom.", actions = listOf("Turn on"))),
        TYPING(BarMode.TYPING),
        TYPED(BarMode.TYPING, typed = "remind me to water the plants tomorrow at 8 and also call the bank about the card"),
        TYPED_OVER_ANSWER(BarMode.TYPING, typed = "and tomorrow?", card = card("tell me about the monsoon", LONG_ANSWER, canChat = true)),
        RTL_ANSWER(BarMode.IDLE, card = card("ما هو الطقس اليوم؟", "الجو صافٍ في دبي، 31 درجة.", canChat = true)),
        RTL_WORDS(BarMode.LISTENING, pill = "اتصل بأمي من فضلك وقل لها إنني سأتأخر قليلا اليوم"),
        ;

        @androidx.compose.runtime.Composable
        fun Bar(overHome: Boolean, shown: Boolean, expanding: Boolean) = AssistantBar(
            face = if (overHome) DockFace("Search", R.drawable.ic_hi_search, R.drawable.ic_hi_search) else null,
            shown = shown,
            mode = mode,
            pillText = pill,
            placeholder = "Ask Ponshi",
            level = { voice },
            typed = typed,
            card = card,
            seeing = seeing,
            expanding = expanding,
            onAction = {},
            onMic = {},
            onClose = {},
            onTyping = {},
            onTyped = {},
            onConfirm = {},
            onReject = {},
            onExpand = {},
            onExpanded = {},
            heard = heard,
        )
    }

    companion object {
        private const val PHONE = "w411dp-h891dp-420dpi"
        private const val SMALL = "w320dp-h568dp-320dpi"
        private const val LANDSCAPE = "w740dp-h360dp-land-320dpi"
        private const val TABLET = "w1280dp-h800dp-land-240dpi"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shots(): List<Array<Any>> = buildList {
            State.entries.forEach { add(Shot(it, tag = "solid")) }
            listOf(State.WORDS, State.LONG, State.CONFIRM, State.CHOICES, State.SPEAKING, State.UNHEARD, State.THINKING, State.IDLE, State.NEEDS_ACCESS).forEach {
                add(Shot(it, glass = true, tag = "glass-dark"))
                add(Shot(it, glass = true, dark = false, tag = "glass-light"))
            }
            listOf(State.IDLE, State.WORDS, State.CONFIRM).forEach { add(Shot(it, overHome = true, tag = "home")) }
            listOf(State.LONG_WORDS, State.CONFIRM_LONG, State.MANY_CHOICES, State.LONG, State.CHOICES, State.UNHEARD, State.NEEDS_ACCESS).forEach {
                add(Shot(it, screen = SMALL, fontScale = 2f, tag = "small-font2"))
                add(Shot(it, screen = LANDSCAPE, tag = "landscape"))
            }
            add(Shot(State.NEEDS_ACCESS, fontScale = 2f, bars = Bars.BUTTONS, tag = "font2"))
            add(Shot(State.NEEDS_ACCESS, screen = LANDSCAPE, fontScale = 2f, bars = Bars.GESTURES, tag = "landscape-font2"))
            listOf(State.CONFIRM, State.LONG, State.IDLE, State.WORDS, State.CHOICES).forEach {
                add(Shot(it, screen = TABLET, tag = "tablet"))
                add(Shot(it, screen = TABLET, glass = true, dark = false, tag = "tablet-glass-light"))
            }
            listOf(State.OPENING, State.SPEAKING, State.PERMISSION, State.TYPED).forEach {
                add(Shot(it, glass = true, overHome = true, tag = "home-glass"))
                add(Shot(it, screen = SMALL, fontScale = 2f, tag = "small-font2"))
            }
            Bars.entries.forEach { bars ->
                val low = bars == Bars.LOW_KEYBOARD
                listOf(State.LONG, State.TYPED).forEach {
                    add(Shot(it, screen = if (low) LANDSCAPE else PHONE, bars = bars, tag = bars.name.lowercase()))
                }
            }
            add(Shot(State.TYPED_OVER_ANSWER, bars = Bars.KEYBOARD, tag = "keyboard"))
            add(Shot(State.TYPED_OVER_ANSWER, screen = LANDSCAPE, bars = Bars.LOW_KEYBOARD, tag = "low_keyboard"))
            listOf(FtwFont.JETBRAINS_MONO, FtwFont.FRAUNCES).forEach { font ->
                listOf(State.LONG, State.CONFIRM, State.WORDS).forEach { add(Shot(it, font = font, tag = font.id)) }
            }
            listOf(0L, 60L, 120L, 200L, 320L).forEach {
                add(Shot(State.LISTENING, overHome = true, moment = Moment.OPENING, after = it, tag = "dock-$it"))
            }
            listOf(0L, 80L, 160L, 240L, 330L).forEach {
                add(Shot(State.LONG, bars = Bars.GESTURES, moment = Moment.EXPANDING, after = it, tag = "chat-$it"))
            }
            listOf(State.CONFIRM, State.RTL_ANSWER, State.RTL_WORDS).forEach { add(Shot(it, rtl = true, tag = "rtl")) }
        }.map { arrayOf(it) }
    }
}

private val CALL_MOM = card("okay call mom", "Do you want me to call Mom?", choices = listOf(AssistantChoice("a", "Call", "Mobile ··1234")))

private fun card(
    heard: String,
    text: String,
    announce: Boolean = true,
    choices: List<AssistantChoice> = emptyList(),
    actions: List<String> = emptyList(),
    canChat: Boolean = false,
) = BarCard(heard, text, announce, choices, actions.map { CapsuleAction(it) {} }, canChat)

private const val LONG_SPEECH =
    "can you remind me to pick up the dry cleaning on the way home and then also text Priya that I will be about twenty minutes " +
        "late because the meeting ran over and ask her whether she wants me to bring anything from the bakery next to the station"

private const val LONG_ANSWER =
    "The monsoon is a **seasonal change in wind** that brings most of India's rain, usually from June to September.\n\n" +
        "As the land heats up faster than the sea, air rises over it and pulls in moist wind from the Indian Ocean.\n\n" +
        "- It reaches Kerala around 1 June.\n- It covers the whole country by mid July.\n- It starts to leave the north-west in mid September.\n\n" +
        "Farming depends on it: more than half of the country's fields have no other source of water, so a late or weak monsoon " +
        "raises food prices for months.\n\nA second, smaller monsoon reaches the south-east from October to December.\n\n" +
        "Forecasts are updated every week through the season, and the first one for the year comes out in April."
