package com.vkpdeveloper.ftw.link

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.profiles.ProfileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LinkProfileTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun selectingActiveProfileSucceeds() {
        val activeId = ProfileStore.activeId(context)
        LinkCalm.profileSet(context, activeId)
        assertEquals(activeId, ProfileStore.activeId(context))
    }

    @Test
    fun selectingMissingProfileFails() {
        val error = assertThrows(LinkError::class.java) { LinkCalm.profileSet(context, "missing-profile") }
        assertEquals("not_found", error.code)
    }
}
