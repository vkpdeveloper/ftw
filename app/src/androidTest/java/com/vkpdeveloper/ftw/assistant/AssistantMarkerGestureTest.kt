package com.vkpdeveloper.ftw.assistant

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantMarkerGestureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val clicks = AtomicInteger()
    private lateinit var marker: AssistantMarkerView
    private var downTime = 0L

    @Before
    fun prepare() {
        instrumentation.runOnMainSync {
            marker = AssistantMarkerView(instrumentation.targetContext)
            marker.setOnClickListener { clicks.incrementAndGet() }
        }
    }

    @After
    fun cleanUp() {
        instrumentation.runOnMainSync { marker.cancelGesture() }
    }

    @Test
    fun singleTapDoesNotActivate() {
        tap()
        waitForDoubleTapTimeout()
        assertEquals(0, clicks.get())
    }

    @Test
    fun doubleTapActivatesOnlyOnSecondRelease() {
        tap()
        SystemClock.sleep(60)
        touch(MotionEvent.ACTION_DOWN)
        assertEquals(0, clicks.get())
        touch(MotionEvent.ACTION_UP)
        assertEquals(1, clicks.get())
        waitForDoubleTapTimeout()
        assertEquals(1, clicks.get())
    }

    @Test
    fun separateTapsDoNotActivate() {
        tap()
        waitForDoubleTapTimeout()
        tap()
        waitForDoubleTapTimeout()
        assertEquals(0, clicks.get())
    }

    @Test
    fun holdActivatesOnceWithoutWaitingForRelease() {
        touch(MotionEvent.ACTION_DOWN)
        waitForLongPress()
        assertEquals(1, clicks.get())
        touch(MotionEvent.ACTION_UP)
        assertEquals(1, clicks.get())
    }

    @Test
    fun holdingSecondTapDoesNotActivateTwice() {
        tap()
        SystemClock.sleep(60)
        touch(MotionEvent.ACTION_DOWN)
        waitForLongPress()
        assertEquals(1, clicks.get())
        touch(MotionEvent.ACTION_UP)
        assertEquals(1, clicks.get())
    }

    @Test
    fun smallMovementStillAllowsHold() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE, x = 25f)
        waitForLongPress()
        assertEquals(1, clicks.get())
    }

    @Test
    fun draggingCancelsHoldAndNextTapCannotCompleteDoubleTap() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE, dragging = true)
        waitForLongPress()
        touch(MotionEvent.ACTION_UP, dragging = true)
        tap()
        assertEquals(0, clicks.get())
    }

    @Test
    fun draggingOnSecondTapDoesNotActivate() {
        tap()
        SystemClock.sleep(60)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE, dragging = true)
        touch(MotionEvent.ACTION_UP, dragging = true)
        waitForLongPress()
        assertEquals(0, clicks.get())
    }

    @Test
    fun canceledTouchDoesNotActivateAndNextHoldWorks() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_CANCEL)
        waitForLongPress()
        assertEquals(0, clicks.get())
        touch(MotionEvent.ACTION_DOWN)
        waitForLongPress()
        assertEquals(1, clicks.get())
    }

    @Test
    fun secondPointerCancelsHold() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_POINTER_DOWN)
        waitForLongPress()
        touch(MotionEvent.ACTION_UP)
        assertEquals(0, clicks.get())
    }

    @Test
    fun hidingOrRemovingMarkerClearsPendingGestures() {
        touch(MotionEvent.ACTION_DOWN)
        instrumentation.runOnMainSync { marker.cancelGesture() }
        waitForLongPress()
        touch(MotionEvent.ACTION_UP)
        assertEquals(0, clicks.get())
        tap()
        instrumentation.runOnMainSync { marker.cancelGesture() }
        SystemClock.sleep(60)
        tap()
        assertEquals(0, clicks.get())
    }

    @Test
    fun accessibilityClickStillActivates() {
        instrumentation.runOnMainSync { marker.performClick() }
        assertEquals(1, clicks.get())
    }

    private fun tap() {
        touch(MotionEvent.ACTION_DOWN)
        SystemClock.sleep(50)
        touch(MotionEvent.ACTION_UP)
    }

    private fun touch(action: Int, x: Float = 24f, dragging: Boolean = false) {
        instrumentation.runOnMainSync {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, x, 24f, 0)
            marker.handleTouch(event, dragging)
            event.recycle()
        }
    }

    private fun waitForLongPress() {
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        instrumentation.waitForIdleSync()
    }

    private fun waitForDoubleTapTimeout() {
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
        instrumentation.waitForIdleSync()
    }
}
