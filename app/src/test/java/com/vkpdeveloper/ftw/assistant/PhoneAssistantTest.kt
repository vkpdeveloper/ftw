package com.vkpdeveloper.ftw.assistant

import android.app.Application
import android.app.role.RoleManager
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.ai.AiSurfaces
import com.vkpdeveloper.ftw.data.Prefs
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PhoneAssistantTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val roles = shadowOf(context.getSystemService(RoleManager::class.java))
    private val service by lazy { Robolectric.buildService(FtwVoiceInteractionService::class.java).create().get() }

    @Before
    fun setUp() {
        Prefs(context).aiMode = AiMode.ON
    }

    /** Anyone else would be asked by Android which app to use, for an assistant they never picked. */
    @Test
    fun `answers a headset button only while it is the phone's assistant`() {
        PhoneAssistant.sync(context)
        assertFalse(answersHeadset())

        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        service.onReady()
        assertTrue(answersHeadset())

        roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
        service.onShutdown()
        assertFalse(answersHeadset())
    }

    /** Android ends the app as it hands the role over, so nothing tells it. */
    @Test
    fun `the next start notices that another assistant was picked`() {
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        AiSurfaces.syncIfUpdated(context)
        assertTrue(answersHeadset())
        roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
        AiSurfaces.syncIfUpdated(context)
        assertFalse(answersHeadset())
    }

    @Test
    fun `with AI off it lets go of the headset button`() {
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        service.onReady()
        assertTrue(answersHeadset())
        Prefs(context).aiMode = AiMode.OFF
        PhoneAssistant.sync(context)
        assertFalse(answersHeadset())
    }

    /** The app starting, in the background, just as the user turns AI on. */
    @Test
    fun `two looks at once end with the latest AI level`() {
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        Prefs(context).aiMode = AiMode.OFF
        val halfway = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val slow = object : ContextWrapper(context) {
            override fun getPackageManager(): PackageManager {
                halfway.countDown()
                goOn.await()
                return super.getPackageManager()
            }
        }
        val starting = thread { PhoneAssistant.sync(slow) }
        halfway.await()
        Prefs(context).aiMode = AiMode.ON
        val turnedOn = thread { PhoneAssistant.sync(context) }
        turnedOn.join(500)
        goOn.countDown()
        starting.join()
        turnedOn.join()
        assertTrue(answersHeadset())
    }

    /** What Android sends for a Bluetooth headset's button and for a wired one, held down. */
    private fun answersHeadset(): Boolean {
        val answers = listOf(Intent.ACTION_VOICE_COMMAND, "android.speech.action.WEB_SEARCH").map { action ->
            context.packageManager.queryIntentActivities(Intent(action).addCategory(Intent.CATEGORY_DEFAULT), 0)
                .any { it.activityInfo.packageName == context.packageName }
        }
        assertTrue("one without the other: $answers", answers.distinct().size == 1)
        return answers.first()
    }
}
