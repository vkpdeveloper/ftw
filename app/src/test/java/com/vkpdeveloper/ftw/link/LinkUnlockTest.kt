package com.vkpdeveloper.ftw.link

import android.app.Application
import android.content.Context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkUnlockTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val nonce = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

    @Test
    fun `unlock and sudo stay off for every computer until turned on`() {
        LinkPermissions.clear(context)
        val unlock = LinkPermissions.accessFor("unlock.ask")!!
        val sudo = LinkPermissions.accessFor("sudo.ask")!!
        assertEquals(LinkUnlock.UNLOCK_ACCESS, unlock.key)
        assertEquals(LinkUnlock.SUDO_ACCESS, sudo.key)
        assertFalse(unlock.defaultOn)
        assertFalse(sudo.defaultOn)
        LinkUnlock.REQUESTS.forEach { assertFalse(it, LinkPermissions.allows(context, "aaaa", it)) }
        assertFalse(LinkPermissions.allows(context, "aaaa", LinkUnlock.RESULT))
        assertTrue(unlock.features.contains(LinkUnlock.UNLOCK_FEATURE))
        assertTrue(sudo.features.contains(LinkUnlock.SUDO_FEATURE))
    }

    @Test
    fun `screen and keychain unlock refuse remote connections`() {
        assertTrue(LinkUnlock.localPath(LinkWire.Path.USB))
        assertTrue(LinkUnlock.localPath(LinkWire.Path.WIFI))
        assertFalse(LinkUnlock.localPath(LinkWire.Path.TAILSCALE))
        assertFalse(LinkUnlock.localPath(LinkWire.Path.RELAY))
    }

    @Test
    fun `login keychain uses the unlock switch and a separate signature`() {
        val access = LinkPermissions.accessFor("unlock.keychain")!!
        assertEquals(LinkUnlock.UNLOCK_ACCESS, access.key)
        assertTrue(access.features.contains(LinkUnlock.KEYCHAIN_FEATURE))
        assertTrue(LinkUnlock.REQUESTS.contains("unlock.keychain"))
        val expected = "calmos-keychain-v1\n$nonce\n0123456789abcdef".toByteArray()
        assertArrayEquals(expected, LinkUnlock.keychainPayload(nonce, "0123456789abcdef"))
    }

    @Test
    fun `the sudo payload is byte for byte what pam_calmos checks`() {
        // calmos_core.c: "calmos-sudo-v1\n<nonce>\n<user>\n<host>\n<command>", no trailing newline.
        val expected = "calmos-sudo-v1\n$nonce\nvaibhav\nmac-mini\nsudo rm -rf /tmp/x".toByteArray()
        assertArrayEquals(expected, LinkUnlock.sudoPayload(nonce, "vaibhav", "mac-mini", "sudo rm -rf /tmp/x"))
    }

    @Test
    fun `the admin prompt payload is byte for byte what CalmOSAuth checks`() {
        val expected = "calmos-auth-v1\nTm9uY2U=\nvaibhav\nmac-mini\nsystem.preferences.sharing\n/System/Applications/System Settings.app"
            .toByteArray(Charsets.UTF_8)
        assertArrayEquals(
            expected,
            LinkUnlock.authPayload("Tm9uY2U=", "vaibhav", "mac-mini", "system.preferences.sharing", "/System/Applications/System Settings.app"),
        )
    }

    @Test
    fun `only right names pass, and the app asking is named`() {
        assertTrue(LinkUnlock.validRight("system.preferences.sharing"))
        assertTrue(LinkUnlock.validRight("system.services.systemconfiguration.network"))
        assertFalse(LinkUnlock.validRight(""))
        assertFalse(LinkUnlock.validRight("rm -rf /"))
        assertFalse(LinkUnlock.validRight("system.preferences\nfake"))
        assertEquals("System Settings", LinkUnlock.asker("/System/Applications/System Settings.app"))
        assertEquals("Installer", LinkUnlock.asker("/System/Library/CoreServices/Installer.app/Contents/MacOS/Installer"))
        assertEquals("some-tool", LinkUnlock.asker("/usr/libexec/some-tool"))
        assertEquals("An app", LinkUnlock.asker("?"))
    }

    @Test
    fun `the unlock payload names the nonce, the computer and the time`() {
        val expected = "calmos-unlock-v1\n$nonce\n0123456789abcdef\n1765700000000".toByteArray()
        assertArrayEquals(expected, LinkUnlock.unlockPayload(nonce, "0123456789abcdef", 1765700000000))
    }

    @Test
    fun `only a real nonce is signed`() {
        assertTrue(LinkUnlock.validNonce(nonce))
        assertFalse(LinkUnlock.validNonce(""))
        assertFalse(LinkUnlock.validNonce("AAEC"))
        assertFalse(LinkUnlock.validNonce("not base64 at all!"))
        assertFalse(LinkUnlock.validNonce("A".repeat(200)))
    }

    @Test
    fun `turning unlock off or unpairing drops the key the sealed password needs`() {
        LinkPermissions.clear(context)
        val prefs = context.getSharedPreferences("link_unlock", Context.MODE_PRIVATE)
        prefs.edit().putString("aaaa", "sealed").putString("bbbb", "sealed").commit()
        assertTrue(LinkUnlock.isSetUp(context, "aaaa"))
        val unlock = LinkPermissions.all.single { it.key == LinkUnlock.UNLOCK_ACCESS }
        LinkPermissions.set(context, "aaaa", unlock, true)
        assertTrue(LinkUnlock.isSetUp(context, "aaaa"))
        LinkPermissions.set(context, "aaaa", unlock, false)
        assertFalse(LinkUnlock.isSetUp(context, "aaaa"))
        assertTrue(LinkUnlock.isSetUp(context, "bbbb"))
        LinkPermissions.forget(context, "bbbb")
        assertFalse(LinkUnlock.isSetUp(context, "bbbb"))
    }

    @Test
    fun `the phone counts as unlocked by hand only within the window`() {
        assertFalse(RecentUnlock.within(0, 1_000, RecentUnlock.WINDOW_MS))
        assertTrue(RecentUnlock.within(1_000, 1_000 + RecentUnlock.WINDOW_MS, RecentUnlock.WINDOW_MS))
        assertFalse(RecentUnlock.within(1_000, 1_001 + RecentUnlock.WINDOW_MS, RecentUnlock.WINDOW_MS))
        assertFalse(RecentUnlock.within(5_000, 1_000, RecentUnlock.WINDOW_MS))
    }
}
