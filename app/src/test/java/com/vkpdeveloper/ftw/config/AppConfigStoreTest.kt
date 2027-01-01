package com.vkpdeveloper.ftw.config

import android.app.Application
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.storage.FtwRoot
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppConfigStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(context)
    private val file = File(FtwRoot.internalDirectory(context), "config.json")

    @Test
    fun `an uninstalled app loses its name, a failed check does not`() {
        val stored = mapOf(
            "com.installed" to "Mail",
            "com.gone" to "Old",
            "com.unknown" to "Bank",
            "com.blank" to "",
            "com.number" to 3,
            "APP_THEME" to "dark",
        )
        val checked = mutableListOf<String>()

        val renamed = AppConfigStore.renamedApps(stored) { pkg ->
            checked += pkg
            if (pkg == "com.gone") throw PackageManager.NameNotFoundException(pkg)
            if (pkg == "com.unknown") throw RuntimeException("Package manager has died")
        }

        assertEquals(mapOf("com.installed" to "Mail", "com.unknown" to "Bank"), renamed)
        assertEquals(listOf("com.installed", "com.gone", "com.unknown"), checked)
    }

    @Test
    fun `the file is written only when its text changes`() = runBlocking {
        assertTrue(AppConfigStore.snapshotNow(context))
        val text = file.readText()
        val old = 1_700_000_000_000L
        assertTrue(file.setLastModified(old))
        prefs.configFileLastModified = old

        assertTrue(AppConfigStore.snapshotNow(context))
        assertEquals(old, file.lastModified())
        assertEquals(text, file.readText())

        prefs.homeAppsNum = prefs.homeAppsNum - 1
        assertTrue(AppConfigStore.snapshotNow(context))
        assertEquals(prefs.homeAppsNum, JSONObject(file.readText()).getJSONObject("home").getInt("appsNum"))
        assertEquals(file.lastModified(), prefs.configFileLastModified)
    }

    @Test
    fun `a skipped write still marks the file as seen`() = runBlocking {
        assertTrue(AppConfigStore.ensureExists(context))
        val touched = 1_700_000_000_000L
        assertTrue(file.setLastModified(touched))

        assertTrue(AppConfigStore.ensureExists(context))
        assertEquals(touched, file.lastModified())
        assertEquals(touched, prefs.configFileLastModified)
    }
}
