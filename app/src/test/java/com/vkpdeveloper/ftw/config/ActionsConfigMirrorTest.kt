package com.vkpdeveloper.ftw.config

import android.app.Application
import com.vkpdeveloper.ftw.actions.ActionsSettings
import com.vkpdeveloper.ftw.actions.WritingStyle
import com.vkpdeveloper.ftw.storage.FtwRoot
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ActionsConfigMirrorTest {
    @Test
    fun howYouWriteIsSavedToConfigJson() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        ActionsSettings(context).update { it.copy(writing = WritingStyle(work = "brief", neverSay = listOf("Kindly"))) }
        AppConfigStore.snapshotNow(context)
        val file = requireNotNull(FtwRoot.dir(context)?.findFile("config.json"))
        val text = requireNotNull(context.contentResolver.openInputStream(file.uri)).bufferedReader().use { it.readText() }
        val writing = WritingStyle.fromJson(JSONObject(text).getJSONObject("actions").getJSONObject("writing"))
        assertEquals(WritingStyle(work = "brief", neverSay = listOf("Kindly")), writing)
    }
}
