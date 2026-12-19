package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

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
        ok("run-as", "com.example.app", "cat", "shared_prefs/app.xml")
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
    fun `a second app can't ride along on a test app's command`() {
        no("am", "start", "-n", "com.example.app/.Main", "-n", "com.android.settings/.Settings")
        no("am", "start", "-n", "com.example.app/.Main", "-p", "com.whatsapp")
        no("am", "start", "-n", "com.example.app/.Main", "intent:#Intent;component=com.android.settings/.Settings;end")
        no("am", "start", "-n", "com.example.app/.Main", "--selector", "-n", "com.whatsapp/.Main")
        no("am", "broadcast", "-p", "com.example.app", "-e")
        no("pm", "suspend", "com.example.app", "com.whatsapp")
        no("pm", "clear", "com.example.app", "com.whatsapp")
        no("pm", "grant", "com.example.app", "android.permission.CAMERA", "com.whatsapp")
        no("am", "force-stop", "com.example.app", "com.whatsapp")
        no("am", "set-debug-app", "-w", "com.example.app", "com.whatsapp")
        no("am", "instrument", "-w", "com.example.app/x.Runner", "com.whatsapp/x.Runner")
        no("monkey", "-p", "com.example.app", "-p", "com.whatsapp", "100")
        no("monkey", "-p", "com.example.app", "--pkg-whitelist-file", "/sdcard/apps.txt", "100")
        no("monkey", "-p")
        no("run-as", "com.example.app", "find", ".", "-exec", "sh", "-c", "rm -rf files", ";")
        ok("pm", "clear", "--user", "0", "com.example.app")
        ok("pm", "uninstall", "-k", "com.example.app")
        ok("am", "set-inactive", "com.example.app", "true")
        ok("am", "instrument", "-w", "-r", "-e", "class", "com.example.app.LoginTest", "com.example.app.test/androidx.test.runner.AndroidJUnitRunner".replace("com.example.app.test", "com.example.app"))
        ok("am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", "https://example.com", "-n", "com.example.app/.Main", "--es", "user", "test")
        ok("monkey", "-p", "com.example.app", "--throttle", "100", "-v", "500")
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
        ok("am", "stack", "list")
        ok("dumpsys", "battery")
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

    @Test
    fun `commands that change the phone or drive its screen are refused`() {
        no("input", "tap", "100", "200")
        no("input", "text", "hello")
        no("am", "stack", "remove", "12")
        no("am", "stack", "move-task", "12", "3", "true")
        no("dumpsys", "battery", "set", "level", "5")
        no("dumpsys", "battery", "unplug")
        no("dumpsys", "batterystats", "--reset")
        no("monkey", "-p", "com.example.app", "-f", "/data/local/tmp/s.txt", "1")
        no("monkey", "-p", "com.example.app", "--port", "1080")
    }

    @Test
    fun `an uninstall names the app it removes`() {
        assertEquals("com.example.app", DevShellPolicy.uninstalled(listOf("pm", "uninstall", "com.example.app")))
        assertEquals("com.example.app", DevShellPolicy.uninstalled(listOf("cmd", "package", "uninstall", "-k", "com.example.app")))
        assertEquals(null, DevShellPolicy.uninstalled(listOf("pm", "clear", "com.example.app")))
        assertEquals(null, DevShellPolicy.uninstalled(listOf("logcat", "-d")))
    }

    /** docs/dev-policy-vectors.json, which the computer's devpolicy.ts is tested against too. */
    @Test
    fun `the shared cases hold, so the phone and computer copies agree`() {
        val file = listOf(File("../docs/dev-policy-vectors.json"), File("docs/dev-policy-vectors.json")).first { it.exists() }
        val vectors = JSONObject(file.readText())
        val apps = vectors.getJSONArray("tests").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        fun cases(name: String): List<List<String>> = vectors.getJSONArray(name).let { all ->
            (0 until all.length()).map { i -> (all.get(i) as JSONArray).let { c -> (0 until c.length()).map { c.getString(it) } } }
        }
        val allow = cases("allow")
        val refuse = cases("refuse")
        assertTrue(allow.isNotEmpty() && refuse.isNotEmpty())
        for (argv in allow) assertNull(argv.joinToString(" "), DevShellPolicy.check(argv, apps))
        for (argv in refuse) assertNotNull(argv.joinToString(" "), DevShellPolicy.check(argv, apps))
    }
}
