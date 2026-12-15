package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.LinkPeers
import com.vkpdeveloper.ftw.link.LinkRelay
import com.vkpdeveloper.ftw.link.RelayDevice
import com.vkpdeveloper.ftw.link.RelaySignal
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Settings > Computers with no computer paired yet: the relay and the account's computers are there to start from. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ComputersPageRelayTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        LinkPeers.clear(context)
        Prefs(context).companionEnabled = true
    }

    @After
    fun tearDown() = LinkRelay.onSignal(context, RelaySignal.Devices(emptyList()))

    private fun showPage() = compose.setContent {
        FtwTheme(darkTheme = true) {
            ComputersPage(
                prefs = Prefs(context),
                onEnable = { _, _ -> },
                onBack = {},
                onPair = {},
                onOpenNotificationApps = {},
                onOpenControl = {},
                onOpenComputer = {},
            )
        }
    }

    @Test
    fun `the relay row shows with no computer paired`() {
        showPage()
        compose.onNodeWithText("Relay").assertExists()
        compose.onNodeWithText("Sign in with Google").assertExists()
    }

    @Test
    fun `computers on the account show with Pair`() {
        LinkRelay.onSignal(context, RelaySignal.Devices(listOf(RelayDevice("ab".repeat(32), "Mac mini", "macos", "computer", 1))))
        showPage()
        compose.onNodeWithText("On your account", ignoreCase = true).assertExists()
        compose.onNodeWithText("Mac mini").assertExists()
        compose.onNodeWithText("Pair").assertExists()
    }
}
