package com.vkpdeveloper.ftw.config

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LabsConfigTest {
    @Test
    fun devModeSurvivesTheFile() {
        val on = LabsConfig(devMode = true, devApps = listOf("com.a.b", "org.c.d"), devShell = true, devDisplay = true, devMultiDisplay = true, backgroundRuns = true)
        assertEquals(on, LabsConfig.fromJson(JSONObject(on.toJson().toString())))
    }

    @Test
    fun devModeIsOffByDefault() {
        val labs = LabsConfig.fromJson(JSONObject("{}"))
        assertFalse(labs.devMode)
        assertFalse(labs.devShell)
        assertFalse(labs.devDisplay)
        assertFalse(labs.devMultiDisplay)
        assertFalse(labs.backgroundRuns)
        assertEquals(emptyList<String>(), labs.devApps)
    }

    @Test
    fun badPackageNamesAreDropped() {
        val json = JSONObject().put("devApps", JSONArray(listOf("com.a.b", "not a package", "com.a.b", "x")))
        assertEquals(listOf("com.a.b"), LabsConfig.fromJson(json).devApps)
    }
}
