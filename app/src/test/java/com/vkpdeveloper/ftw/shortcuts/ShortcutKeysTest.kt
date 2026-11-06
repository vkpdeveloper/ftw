package com.vkpdeveloper.ftw.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutKeysTest {
    @Test
    fun `ids with slashes and colons survive the round trip`() {
        listOf(
            "com.android.chrome" to "https://antmascot.com/app?src=pwa",
            "com.whatsapp" to "jid:12345@s.whatsapp.net",
            "com.google.android.apps.maps" to "a/b/c",
        ).forEach { (pkg, id) ->
            assertEquals(pkg to id, ShortcutKeys.decode(ShortcutKeys.encode(pkg, id)))
        }
    }

    @Test
    fun `apps, links and broken keys are not shortcuts`() {
        listOf(
            "com.android.chrome",
            "link:5f2c",
            "shortcut:",
            "shortcut:/id",
            "shortcut:com.whatsapp/",
            "shortcut:com.whatsapp",
        ).forEach { assertNull(it, ShortcutKeys.decode(it)) }
    }
}
