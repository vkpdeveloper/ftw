package com.vkpdeveloper.ftw.ui.compose.gesture

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Home in small: profile swipes on the whole screen except a bottom zone (home line and dock). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FtwGesturesSidewaysTest {
    @get:Rule
    val compose = createComposeRule()

    private var sideways = 0
    private var ups = 0

    @Before
    fun setUp() {
        var zoneTop = Float.POSITIVE_INFINITY
        compose.setContent {
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag("home")
                    .ftwGestures(
                        FtwGestures(
                            onSwipeLeft = { sideways++ },
                            onSwipeRight = { sideways++ },
                            onSwipeUp = { ups++ },
                            sidewaysAbove = { zoneTop },
                        )
                    )
            ) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(120.dp)
                        .testTag("zone")
                        .onGloballyPositioned { zoneTop = it.boundsInParent().top },
                )
            }
        }
    }

    @Test
    fun sidewaysSwipesInTheBottomZoneDoNothing() {
        compose.onNodeWithTag("zone").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("zone").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(0, sideways)
    }

    @Test
    fun sidewaysSwipesAboveTheZoneStillFire() {
        compose.onNodeWithTag("home").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(1, sideways)
    }

    @Test
    fun upwardSwipesInTheZoneAreUntouched() {
        compose.onNodeWithTag("zone").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertEquals(1, ups)
    }
}
