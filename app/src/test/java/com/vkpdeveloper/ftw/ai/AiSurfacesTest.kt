package com.vkpdeveloper.ftw.ai

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AiSurfacesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun state(alias: String) = context.packageManager.getComponentEnabledSetting(
        ComponentName(context.packageName, "com.vkpdeveloper.ftw.ai.text.$alias"),
    )

    @Test
    fun `ask and rewrite are in selection menus only while AI is on`() {
        AiSurfaces.start(context)
        AiGate.setMode(context, AiMode.ON)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state("AskFtwText"))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state("RewriteWithFtw"))

        AiGate.setMode(context, AiMode.LOCAL)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state("AskFtwText"))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state("RewriteWithFtw"))
    }
}
