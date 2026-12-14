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
class LinkSecretsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val nonce = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

    @Test
    fun `secrets and ssh stay off for every computer until turned on`() {
        LinkPermissions.clear(context)
        val access = LinkPermissions.accessFor("secret.ask")!!
        assertEquals(LinkSecrets.ACCESS, access.key)
        assertEquals(access, LinkPermissions.accessFor("ssh.sign"))
        assertFalse(access.defaultOn)
        LinkSecrets.REQUESTS.forEach { assertFalse(it, LinkPermissions.allows(context, "aaaa", it)) }
        assertTrue(access.features.containsAll(setOf(LinkSecrets.SECRETS_FEATURE, LinkSecrets.SSH_FEATURE)))
    }

    @Test
    fun `turning secrets on lets only that computer ask`() {
        LinkPermissions.clear(context)
        val access = LinkPermissions.accessFor("secret.ask")!!
        LinkPermissions.set(context, "aaaa", access, true)
        assertTrue(LinkPermissions.allows(context, "aaaa", "secret.ask"))
        assertTrue(LinkPermissions.allows(context, "aaaa", "ssh.sign"))
        assertFalse(LinkPermissions.allows(context, "bbbb", "secret.ask"))
        LinkPermissions.clear(context)
    }

    @Test
    fun `the secret payload names the request, the computer and the secret`() {
        val expected = "calmos-secret-v1\n$nonce\n0123456789abcdef\ngit-github".toByteArray()
        assertArrayEquals(expected, LinkSecrets.secretPayload(nonce, "0123456789abcdef", "git-github"))
    }

    @Test
    fun `secret ids are the computer's short ids, never free text`() {
        assertTrue(LinkSecrets.validId("s_8f3a91c2"))
        assertTrue(LinkSecrets.validId("a".repeat(64)))
        assertFalse(LinkSecrets.validId("short"))
        assertFalse(LinkSecrets.validId("a".repeat(65)))
        assertFalse(LinkSecrets.validId("github password"))
        assertFalse(LinkSecrets.validId("aaaa|bbbbbbbb"))
        assertFalse(LinkSecrets.validId("ééééééééé"))
    }

    @Test
    fun `turning secrets off or unpairing drops only that computer's keys`() {
        LinkPermissions.clear(context)
        val prefs = context.getSharedPreferences("link_secrets", Context.MODE_PRIVATE)
        prefs.edit().putString("aaaa|s_00000001", "x").putString("aaaa|s_00000002", "x").putString("bbbb|s_00000001", "x").commit()
        LinkPermissions.set(context, "aaaa", LinkPermissions.accessFor("secret.ask")!!, false)
        assertFalse(LinkSecrets.holds(context, "aaaa", "s_00000001"))
        assertFalse(LinkSecrets.holds(context, "aaaa", "s_00000002"))
        assertTrue(LinkSecrets.holds(context, "bbbb", "s_00000001"))
        LinkPermissions.forget(context, "bbbb")
        assertFalse(LinkSecrets.holds(context, "bbbb", "s_00000001"))
    }
}
