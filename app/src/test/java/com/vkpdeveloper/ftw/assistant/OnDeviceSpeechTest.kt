package com.vkpdeveloper.ftw.assistant

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OnDeviceSpeechTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the language pack answer is reused for a day and only for that language`() {
        assertNull(OnDeviceSpeech.cached(context, "en-IN"))
        OnDeviceSpeech.remember(context, "en-IN", installed = true)
        val now = System.currentTimeMillis()
        assertEquals(true, OnDeviceSpeech.cached(context, "en-IN", now))
        assertNull(OnDeviceSpeech.cached(context, "hi-IN", now))
        assertNull(OnDeviceSpeech.cached(context, "en-IN", now + 25 * 60 * 60_000L))

        OnDeviceSpeech.remember(context, "en-IN", installed = false)
        assertEquals(false, OnDeviceSpeech.cached(context, "en-IN"))
    }
}
