package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.Manifest
import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Without the microphone, CalmOS as the phone's assistant breaks voice typing in every other app. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneAssistantRowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun openPage() {
        val prefs = Prefs(context).apply { aiMode = AiMode.ON }
        compose.setContent {
            FtwTheme(darkTheme = true) { AiPage(prefs, ChatGptUiState(), {}, {}, {}, {}, {}, {}, {}, {}) }
        }
    }

    @Test
    fun `asks for the microphone before the phone's picker`() {
        setUp()
        assertNull("the picker waits", started())
        compose.onNodeWithText("Continue").performClick()
        compose.waitForIdle()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        started()
        comeBack()
        assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, started()?.action)
        comeBack()
        assertNull("only once", started())
    }

    @Test
    fun `without the microphone the picker stays shut`() {
        setUp()
        compose.onNodeWithText("Continue").performClick()
        compose.waitForIdle()
        started()
        comeBack()
        assertNull(started())
    }

    @Test
    fun `not now means the picker stays shut, also when the microphone is allowed later`() {
        setUp()
        compose.onNodeWithText("Not now").performClick()
        compose.waitForIdle()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        comeBack()
        assertNull(started())
    }

    @Test
    fun `opens the picker at once when the microphone is allowed`() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        setUp()
        assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, started()?.action)
    }

    private fun setUp() {
        compose.onNodeWithText("Set up").performClick()
        compose.waitForIdle()
    }

    private fun comeBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun started(): Intent? = shadowOf(context).nextStartedActivity
}
