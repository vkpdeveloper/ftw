package com.vkpdeveloper.ftw.link

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RetiredSecretsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `passwords and ssh keys is offered no more`() {
        assertTrue(LinkPermissions.all.none { it.key == RetiredSecrets.ACCESS })
        listOf("secret.key", "secret.ask", "ssh.key", "ssh.sign").forEach { assertNull(it, LinkPermissions.accessFor(it)) }
        assertTrue(LinkPermissions.all.none { "secrets" in it.features || "ssh" in it.features })
    }

    @Test
    fun `an older version's keys and switch go on start, unlock and sudo stay`() {
        LinkPermissions.clear(context)
        context.getSharedPreferences(RetiredSecrets.FILE, Context.MODE_PRIVATE).edit { putString("aaaa|s_1", "sealed") }
        context.getSharedPreferences("link_access", Context.MODE_PRIVATE).edit {
            putString("aaaa", """{"secrets":true,"unlock":true,"sudo":true}""")
        }
        reload()

        RetiredSecrets.cleanUp(context)

        assertTrue(context.getSharedPreferences(RetiredSecrets.FILE, Context.MODE_PRIVATE).all.isEmpty())
        assertEquals(mapOf("unlock" to true, "sudo" to true), LinkPermissions.choices.value["aaaa"])
        val saved = context.getSharedPreferences("link_access", Context.MODE_PRIVATE).getString("aaaa", null)!!
        assertFalse(saved.contains("secrets"))
        assertTrue(saved.contains("unlock") && saved.contains("sudo"))
    }

    /** LinkPermissions loads once per process; this test reads the file again. */
    private fun reload() {
        val field = LinkPermissions::class.java.getDeclaredField("loaded")
        field.isAccessible = true
        field.setBoolean(LinkPermissions, false)
    }
}
