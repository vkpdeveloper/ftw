package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.app.Application
import android.os.UserHandle
import com.vkpdeveloper.ftw.data.AppModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EssentialsInstalledTest {
    private val own = UserHandle.getUserHandleForUid(0)
    private val work = UserHandle.getUserHandleForUid(10 * 100_000)

    private fun app(pkg: String, user: UserHandle) = AppModel(pkg, null, pkg, null, user = user)
    private fun slot(pkg: String, user: String) = EssentialApp(0, pkg, pkg, "", user)

    @Test
    fun `a slot shows only while its app is in the loaded list, for the right profile`() {
        val apps = listOf(app("maps", own), app("mail", work))

        assertTrue(Essentials.isInstalled(slot("maps", own.toString()), apps, own.toString()))
        assertTrue(Essentials.isInstalled(slot("mail", work.toString()), apps, own.toString()))
        assertFalse(Essentials.isInstalled(slot("mail", own.toString()), apps, own.toString()))
        assertFalse(Essentials.isInstalled(slot("gone", own.toString()), apps, own.toString()))
    }

    @Test
    fun `a slot saved for a profile that is gone falls back to the main profile`() {
        val apps = listOf(app("maps", own))

        assertTrue(Essentials.isInstalled(slot("maps", "UserHandle{99}"), apps, own.toString()))
        assertTrue(Essentials.isInstalled(slot("maps", ""), apps, own.toString()))
    }
}
