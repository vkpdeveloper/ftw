package com.vkpdeveloper.ftw.config

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ScreenTimeSettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun screenTimeChoiceMirrorsToConfigAndRestoresFromFile() = runBlocking {
        val prefs = Prefs(context)
        val originalEnabled = prefs.screenTimeEnabled
        val originalRoot = prefs.moneyLogDirectoryUri
        val configFile = File(FtwRoot.internalDirectory(context), "config.json")
        val originalFile = configFile.takeIf { it.exists() }?.readBytes()
        try {
            prefs.moneyLogDirectoryUri = ""
            AppConfigStore.startMirroring(context)
            assertTrue(AppConfigStore.snapshotNow(context))
            for (enabled in listOf(false, true)) {
                instrumentation.runOnMainSync { prefs.screenTimeEnabled = enabled }
                val deadline = System.currentTimeMillis() + 5_000
                while (JSONObject(configFile.readText()).getJSONObject("home").optBoolean("screenTimeEnabled", !enabled) != enabled && System.currentTimeMillis() < deadline) {
                    Thread.sleep(100)
                }
                assertEquals(enabled, JSONObject(configFile.readText()).getJSONObject("home").getBoolean("screenTimeEnabled"))
                assertEquals(enabled, Prefs(context).screenTimeEnabled)
            }
            val edited = JSONObject(configFile.readText())
            edited.getJSONObject("home").put("screenTimeEnabled", false)
            configFile.writeText(edited.toString())
            assertNotNull(AppConfigStore.refresh(context))
            assertEquals(false, Prefs(context).screenTimeEnabled)
        } finally {
            AppConfigStore.stopMirroring(context)
            prefs.screenTimeEnabled = originalEnabled
            prefs.moneyLogDirectoryUri = originalRoot
            if (originalFile == null) configFile.delete() else configFile.writeBytes(originalFile)
        }
    }

    @Test
    fun freshViewModelLoadsScreenTimeDespiteRecentPersistedTimestamp() {
        val prefs = Prefs(context)
        val originalEnabled = prefs.screenTimeEnabled
        val originalUpdated = prefs.screenTimeLastUpdated
        val originalMode = Regex("GET_USAGE_STATS: (\\w+)").find(shell("appops get ${context.packageName} GET_USAGE_STATS"))?.groupValues?.get(1) ?: "default"
        try {
            shell("appops set ${context.packageName} GET_USAGE_STATS allow")
            prefs.screenTimeEnabled = true
            prefs.screenTimeLastUpdated = System.currentTimeMillis()
            lateinit var model: MainViewModel
            instrumentation.runOnMainSync {
                model = MainViewModel(context.applicationContext as Application)
                model.getTodaysScreenTime()
            }
            val deadline = System.currentTimeMillis() + 5_000
            var value: String? = null
            while (value == null && System.currentTimeMillis() < deadline) {
                instrumentation.runOnMainSync { value = model.screenTimeValue.value }
                Thread.sleep(100)
            }
            assertNotNull(value)
        } finally {
            shell("appops set ${context.packageName} GET_USAGE_STATS $originalMode")
            prefs.screenTimeEnabled = originalEnabled
            prefs.screenTimeLastUpdated = originalUpdated
        }
    }

    @Test
    fun disabledScreenTimeDoesNotReadUsageOrUpdateTimestamp() {
        val prefs = Prefs(context)
        val originalEnabled = prefs.screenTimeEnabled
        val originalUpdated = prefs.screenTimeLastUpdated
        try {
            prefs.screenTimeEnabled = false
            prefs.screenTimeLastUpdated = 0
            instrumentation.runOnMainSync {
                MainViewModel(context.applicationContext as Application).getTodaysScreenTime()
            }
            instrumentation.waitForIdleSync()
            assertEquals(0L, prefs.screenTimeLastUpdated)
        } finally {
            prefs.screenTimeEnabled = originalEnabled
            prefs.screenTimeLastUpdated = originalUpdated
        }
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

}
