package com.vkpdeveloper.ftw.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateManifestTest {
    private val sha = "ab".repeat(32)

    private fun json(
        version: Any? = "0.0.86",
        name: String = "CalmOS-v0.0.86-7472279-release.apk",
        size: Long = 12_345_678,
        sha256: Any? = sha,
        url: String = "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.86/CalmOS-v0.0.86-7472279-release.apk",
    ): String = JSONObject()
        .put("tag", "v0.0.86")
        .put("version", version ?: JSONObject.NULL)
        .put("notes", "## What's Changed")
        .put("apk", JSONObject().put("name", name).put("size", size).put("sha256", sha256 ?: JSONObject.NULL).put("url", url))
        .toString()

    @Test
    fun `reads what the updater stored`() {
        val manifest = UpdateManifest.parse(json())!!
        assertEquals("v0.0.86", manifest.tag)
        assertEquals("0.0.86", manifest.version)
        assertEquals("## What's Changed", manifest.notes)
        assertEquals("CalmOS-v0.0.86-7472279-release.apk", manifest.apkName)
        assertEquals(12_345_678L, manifest.apkSize)
        assertEquals(sha, manifest.sha256)
    }

    @Test
    fun `uppercase hashes are read as lowercase`() {
        assertEquals(sha, UpdateManifest.parse(json(sha256 = sha.uppercase()))!!.sha256)
    }

    @Test
    fun `survives the round trip through Prefs`() {
        val manifest = UpdateManifest.parse(json())!!
        assertEquals(manifest, UpdateManifest.parse(manifest.toJson().toString()))
    }

    @Test
    fun `a stored compile profile is kept only when it is sane`() {
        val url = "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.86/CalmOS-v0.0.86-7472279-release-api31.dm"
        fun stored(sha256: String, url: String): UpdateManifest? =
            UpdateManifest.parse(JSONObject(json()).put("profile", JSONObject().put("sha256", sha256).put("url", url)).toString())
        assertEquals(UpdateProfile(sha, url), stored(sha, url)!!.profile)
        val plain = UpdateManifest.parse(json())!!
        assertNull(plain.profile)
        assertEquals(plain, stored("abc", url))
        assertEquals(plain, stored(sha, "https://example.com/release-api31.dm"))
        assertEquals(plain, stored(sha, plain.apkUrl))
    }

    @Test
    fun `a release without a hash is never offered`() {
        assertNull(UpdateManifest.parse(json(sha256 = null)))
        assertNull(UpdateManifest.parse(json(sha256 = "abc")))
    }

    @Test
    fun `rejects anything incomplete or odd`() {
        assertNull(UpdateManifest.parse(json(version = "development")))
        assertNull(UpdateManifest.parse(json(version = null)))
        assertNull(UpdateManifest.parse(json(name = "../evil.apk")))
        assertNull(UpdateManifest.parse(json(name = "CalmOS.zip")))
        assertNull(UpdateManifest.parse(json(size = 0)))
        assertNull(UpdateManifest.parse(json(url = "http://ftw.ordinity.com/x.apk")))
        // One stored from the old site feed is dropped; the next check reads GitHub.
        assertNull(UpdateManifest.parse(json(url = "https://ftw.ordinity.com/android/update/apk/CalmOS-v0.0.86-7472279-release.apk")))
        assertNull(UpdateManifest.parse(json(url = "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.86/Other-release.apk")))
        assertNull(UpdateManifest.parse("""{"error":"Updates unavailable"}"""))
        assertNull(UpdateManifest.parse("not json"))
        assertNull(UpdateManifest.parse(""))
        assertNull(UpdateManifest.parse(null))
    }

    @Test
    fun `release notes read as a short plain list`() {
        val body = """
            Channel: **stable**

            APK build type: **release**

            App version: **0.0.86**

            Desktop version: **0.2.4**

            Source commit: `7472279e`

            ## What's Changed
            * Updates page in Settings by @vkpdeveloper in https://github.com/vkpdeveloper/ftw/pull/189
            * Faster [screen share](https://example.com) by @someone-else in https://github.com/vkpdeveloper/ftw/pull/190

            **Full Changelog**: https://github.com/vkpdeveloper/ftw/compare/v0.0.85...v0.0.86
        """.trimIndent()
        assertEquals("• Updates page in Settings\n• Faster screen share", ReleaseNotes.plain(body))
    }

    @Test
    fun `long notes are cut to a few lines`() {
        val body = (1..30).joinToString("\n") { "* Change $it" }
        assertEquals(3, ReleaseNotes.plain(body, maxLines = 3).lines().size)
    }
}
