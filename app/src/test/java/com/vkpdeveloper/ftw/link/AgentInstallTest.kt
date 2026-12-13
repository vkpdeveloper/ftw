package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentInstallTest {
    @Test
    fun `names stay plain and end in apk`() {
        assertEquals("app-debug.apk", AgentInstall.safeName("/Users/me/proj/app/build/outputs/apk/debug/app-debug.apk"))
        assertEquals("My_App.apk", AgentInstall.safeName("My App"))
        assertEquals("app.apk", AgentInstall.safeName("../.."))
        assertEquals("x.APK", AgentInstall.safeName("C:\\\\build\\\\x.APK"))
    }
}
