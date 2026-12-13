package com.vkpdeveloper.ftw.config

import com.vkpdeveloper.ftw.helper.DeepModeApps
import com.vkpdeveloper.ftw.helper.DeepModeTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusConfigTest {
    @Test
    fun fileWithoutFocusLeavesItAlone() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).focus)
    }

    @Test
    fun pickedAppsAndLengthSurviveTheFile() {
        val focus = FocusConfig(blockedApps = listOf("com.example.game"), defaultMinutes = 90)
        val json = AppConfig(focus = focus).toJson().toString()
        assertEquals(focus, AppConfig.fromJson(JSONObject(json)).focus)
    }

    @Test
    fun anEmptyListStaysEmpty() {
        val json = AppConfig(focus = FocusConfig(blockedApps = emptyList())).toJson().toString()
        assertEquals(emptyList<String>(), AppConfig.fromJson(JSONObject(json)).focus?.blockedApps)
    }

    @Test
    fun missingOrOddValuesFallBack() {
        val focus = FocusConfig.fromJson(JSONObject("""{"defaultMinutes": 7}"""))
        assertEquals(DeepModeApps.clean(DeepModeApps.DEFAULT), focus.blockedApps)
        assertEquals(DeepModeTime.DEFAULT_MINUTES, focus.defaultMinutes)
    }
}
