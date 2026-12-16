package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevShellPolicyTest {
    private val tests = setOf("com.example.app")
    private fun ok(vararg argv: String) = assertNull(argv.joinToString(" "), DevShellPolicy.check(argv.toList(), tests))
    private fun no(vararg argv: String) = assertNotNull(argv.joinToString(" "), DevShellPolicy.check(argv.toList(), tests))

    @Test
    fun `test apps can be cleared, stopped, started and read`() {
        ok("pm", "clear", "com.example.app")
        ok("cmd", "package", "uninstall", "-k", "com.example.app")
        ok("am", "force-stop", "com.example.app")
        ok("am", "start", "-W", "-n", "com.example.app/.MainActivity")
        ok("am", "broadcast", "-a", "x.Y", "-p", "com.example.app")
        ok("am", "instrument", "-w", "com.example.app/androidx.test.runner.AndroidJUnitRunner")
        ok("pm", "grant", "com.example.app", "android.permission.CAMERA")
        ok("run-as", "com.example.app", "ls", "files")
        ok("monkey", "-p", "com.example.app", "-v", "500")
        ok("pidof", "com.example.app")
        ok("cmd", "appops", "set", "com.example.app", "CAMERA", "deny")
    }

    @Test
    fun `other apps and the person's things are refused`() {
        no("pm", "clear", "com.whatsapp")
        no("am", "force-stop", "com.vkpdeveloper.ftw")
        no("am", "start", "-a", "android.intent.action.VIEW")
        no("am", "start", "-n", "com.android.settings/.Settings")
        no("pm", "reset-permissions")
        no("run-as", "com.whatsapp", "cat", "databases/msgstore.db")
        no("run-as", "com.example.app", "rm", "-rf", "files")
        no("dumpsys", "notification")
        no("dumpsys", "account")
        no("settings", "put", "secure", "enabled_accessibility_services", "x")
        no("settings", "put", "global", "adb_wifi_enabled", "0")
        no("wm", "size", "1080x1920")
        no("logcat")
        no("logcat", "-d", "-f", "/sdcard/x")
        no("sh", "-c", "rm -rf /sdcard")
        no("reboot")
        no("input", "screencap")
        no()
    }

    @Test
    fun `reading and test settings are allowed`() {
        ok("getprop", "ro.build.version.sdk")
        ok("dumpsys", "meminfo", "com.example.app")
        ok("settings", "get", "global", "animator_duration_scale")
        ok("settings", "put", "global", "animator_duration_scale", "0")
        ok("settings", "put", "system", "font_scale", "1.3")
        ok("logcat", "-d", "-b", "crash", "-t", "200")
        ok("logcat", "-d", "--pid", "1234", "-v", "threadtime")
        ok("input", "tap", "100", "200")
        ok("wm", "size")
        ok("cmd", "uimode", "night", "yes")
    }

    @Test
    fun `each word is quoted for the shell`() {
        assertEquals("'echo' 'a b' 'it'\\''s'", DevShellPolicy.shellLine(listOf("echo", "a b", "it's")))
        assertEquals("com.example.app", DevShellPolicy.packageOf("com.example.app/.Main"))
        assertTrue(DevShellPolicy.isPackage("com.example.app"))
        assertFalse(DevShellPolicy.isPackage("com.example.app; rm -rf /"))
    }
}
