package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class StreamClockTest {
    @Test
    fun noFrameYetMeansNoStamp() {
        assertNull(StreamClock().stamp(5_000_000))
    }

    @Test
    fun framesOnThePhonesClockGiveStamps() {
        val clock = StreamClock()
        // Encoded 30 ms after it was captured.
        clock.saw(ptsUs = 9_000_000, nowUs = 9_030_000)
        assertEquals(9_100_000L, clock.stamp(9_100_000))
    }

    @Test
    fun framesOnAnotherClockGiveNone() {
        val clock = StreamClock()
        // An encoder that counts from the start of the stream, on a phone up for an hour.
        clock.saw(ptsUs = 33_000, nowUs = 3_600_000_000)
        assertNull(clock.stamp(3_600_000_000))
        // Times ahead of now.
        clock.saw(ptsUs = 9_000_000, nowUs = 8_000_000)
        assertNull(clock.stamp(9_000_000))
        clock.saw(ptsUs = 0, nowUs = 10)
        assertNull(clock.stamp(10))
    }

    @Test
    fun theLatestFrameDecides() {
        val clock = StreamClock()
        clock.saw(ptsUs = 9_000_000, nowUs = 9_010_000)
        clock.saw(ptsUs = 33_000, nowUs = 9_050_000)
        assertNull(clock.stamp(9_060_000))
        clock.saw(ptsUs = 9_070_000, nowUs = 9_080_000)
        assertEquals(9_090_000L, clock.stamp(9_090_000))
    }

    @Test
    fun theReplyCarriesTheStampOnlyWhenAskedAndKnown() {
        assertEquals(123L, StreamClock.touchReply(123, asked = true).getLong("ptsUs"))
        assertFalse(StreamClock.touchReply(123, asked = false).has("ptsUs"))
        assertFalse(StreamClock.touchReply(null, asked = true).has("ptsUs"))
        assertEquals(0, StreamClock.touchReply(null, asked = false).length())
    }
}
