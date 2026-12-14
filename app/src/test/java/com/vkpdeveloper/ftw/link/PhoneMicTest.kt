package com.vkpdeveloper.ftw.link

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class MicPadTest {
    @Test
    fun `holding talks and letting go stops`() {
        val pad = MicPad()
        assertEquals(MicPad.Act.START, pad.press(0))
        assertEquals(MicPad.Mode.HOLDING, pad.mode)
        assertEquals(MicPad.Act.STOP, pad.release(2_000))
        assertEquals(MicPad.Mode.OFF, pad.mode)
    }

    @Test
    fun `a double tap keeps it on and a tap stops it`() {
        val pad = MicPad()
        assertEquals(MicPad.Act.START, pad.press(0))
        assertEquals(MicPad.Act.NONE, pad.release(100))
        assertEquals(MicPad.Mode.WAITING, pad.mode)
        assertEquals(MicPad.Act.LOCK, pad.press(300))
        assertEquals(MicPad.Act.NONE, pad.release(380))
        assertEquals(MicPad.Mode.LOCKED, pad.mode)
        assertEquals(MicPad.Act.NONE, pad.tick(10_000))
        assertEquals(MicPad.Act.STOP, pad.press(20_000))
        assertEquals(MicPad.Act.NONE, pad.release(20_080))
        assertEquals(MicPad.Mode.OFF, pad.mode)
    }

    @Test
    fun `a single quick tap turns off once no second tap comes`() {
        val pad = MicPad()
        pad.press(0)
        pad.release(100)
        assertEquals(MicPad.Act.NONE, pad.tick(300))
        assertEquals(MicPad.Act.STOP, pad.tick(100 + MicPad.DOUBLE_MS))
        assertEquals(MicPad.Mode.OFF, pad.mode)
    }

    @Test
    fun `the pad follows a mic turned on or off elsewhere`() {
        val pad = MicPad()
        pad.sync(on = true, hold = false)
        assertEquals(MicPad.Mode.LOCKED, pad.mode)
        assertEquals(MicPad.Act.STOP, pad.press(0))
        pad.sync(on = true, hold = false)
        pad.sync(on = false, hold = false)
        assertEquals(MicPad.Mode.OFF, pad.mode)
        assertEquals(MicPad.Act.NONE, pad.release(50))
    }

    @Test
    fun `audio is dropped once a quarter second waits unacknowledged`() {
        assertEquals(960, PhoneMic.CHUNK_BYTES)
        assertTrue(MicBacklog.send(0))
        assertTrue(MicBacklog.send(PhoneMic.MAX_BACKLOG_BYTES.toLong()))
        assertFalse(MicBacklog.send(PhoneMic.MAX_BACKLOG_BYTES + 1L))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneMicAccessTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `the mic is off for a computer until turned on`() {
        val access = LinkPermissions.accessFor("mic.ask")
        assertEquals(PhoneMic.ACCESS, access?.key)
        assertEquals(access, LinkPermissions.accessFor("mic.stop"))
        assertFalse(LinkPermissions.isOn(context, "new-computer", access!!))
        assertFalse(LinkPermissions.allows(context, "new-computer", "mic.ask"))
    }

    @Test
    fun `no computer can take the mic while none is connected`() {
        assertFalse(PhoneMic.available(context))
        assertEquals(null, PhoneMic.target(context))
    }
}
