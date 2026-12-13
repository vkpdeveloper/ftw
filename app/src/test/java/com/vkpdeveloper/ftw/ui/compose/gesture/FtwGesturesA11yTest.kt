package com.vkpdeveloper.ftw.ui.compose.gesture

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Home's gestures reach TalkBack (A-01), and a plain tap doesn't wait for a second one (PF-01). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FtwGesturesA11yTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aControlIsAButtonWithItsTapAndHold() {
        var opened = 0
        var options = 0
        compose.setContent {
            Box(
                Modifier
                    .size(100.dp)
                    .testTag("app")
                    .ftwGestures(
                        FtwGestures(
                            onClick = { opened++ },
                            onLongClick = { options++ },
                            labels = GestureLabels(click = "Open", longClick = "Options"),
                        )
                    )
            )
        }
        val config = compose.onNodeWithTag("app").fetchSemanticsNode().config
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        assertEquals("Open", config.getOrNull(SemanticsActions.OnClick)?.label)
        assertEquals("Options", config.getOrNull(SemanticsActions.OnLongClick)?.label)

        compose.onNodeWithTag("app").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("app").performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(1, opened)
        assertEquals(1, options)
    }

    @Test
    fun aSurfaceOffersOnlyItsLabelledGesturesAsActions() {
        var searches = 0
        compose.setContent {
            Box(
                Modifier
                    .size(200.dp)
                    .testTag("home")
                    .ftwGestures(
                        FtwGestures(
                            onClick = {},
                            onDoubleClick = {},
                            onSwipeUp = { searches++ },
                            onSwipeDown = {},
                            labels = GestureLabels(doubleClick = "Lock phone", swipeUp = "Open search"),
                            surface = true,
                            label = "Home",
                        )
                    )
            )
        }
        val config = compose.onNodeWithTag("home").fetchSemanticsNode().config
        assertNull(config.getOrNull(SemanticsActions.OnClick))
        assertNull(config.getOrNull(SemanticsProperties.Role))
        assertEquals(listOf("Home"), config.getOrNull(SemanticsProperties.ContentDescription))
        val actions = config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf("Lock phone", "Open search"), actions.map { it.label })

        compose.runOnIdle { actions.first { it.label == "Open search" }.action() }
        assertEquals(1, searches)
    }

    @Test
    fun aTapFiresAtOnceWithNoDoubleTap() {
        var taps = 0
        compose.setContent {
            Box(Modifier.size(100.dp).testTag("app").ftwGestures(FtwGestures(onClick = { taps++ })))
        }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("app").performTouchInput { down(center); up() }
        compose.mainClock.advanceTimeBy(50)
        assertEquals(1, taps)
    }

    @Test
    fun aTapStillWaitsWhereADoubleTapDoesSomething() {
        var taps = 0
        compose.setContent {
            Box(Modifier.size(100.dp).testTag("app").ftwGestures(FtwGestures(onClick = { taps++ }, onDoubleClick = {})))
        }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("app").performTouchInput { down(center); up() }
        compose.mainClock.advanceTimeBy(50)
        assertEquals(0, taps)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, taps)
    }
}
