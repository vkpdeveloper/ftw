package com.vkpdeveloper.ftw.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseTest {
    private val apk = "CalmOS-v0.0.89-09b47bd-release.apk"
    private val apkSha = "ab".repeat(32)
    private val download = "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.89/"
    private val profile28 = "CalmOS-v0.0.89-09b47bd-release-api28.dm"
    private val profile31 = "CalmOS-v0.0.89-09b47bd-release-api31.dm"

    private fun asset(name: String, size: Long = 1_000, url: String = download + name): JSONObject =
        JSONObject().put("name", name).put("size", size).put("browser_download_url", url)

    /** What a main push publishes: desktop installers and feeds around the one APK. */
    private fun assets(apkAsset: JSONObject = asset(apk, 52_000_000)): List<JSONObject> = listOf(
        asset("CalmOS-0.2.4-arm64.dmg"),
        asset("CalmOS-0.2.4-arm64-mac.zip"),
        asset("CalmOS-Setup-0.2.4.exe"),
        asset("CalmOS-0.2.4.AppImage"),
        asset("latest.yml"),
        asset("latest-mac.yml"),
        asset("latest-linux.yml"),
        apkAsset,
        asset("SHA256SUMS.txt", 600),
    )

    private fun release(
        tag: String = "v0.0.89",
        draft: Boolean = false,
        prerelease: Boolean = false,
        body: Any? = "## What's Changed\n* Faster sharing by @vkpdeveloper in https://github.com/vkpdeveloper/ftw/pull/194",
        assets: List<JSONObject> = assets(),
    ): String = JSONObject()
        .put("tag_name", tag)
        .put("name", "CalmOS Stable - $tag")
        .put("draft", draft)
        .put("prerelease", prerelease)
        .put("body", body ?: JSONObject.NULL)
        .put("assets", JSONArray(assets))
        .toString()

    private val sums = listOf(
        "${"01".repeat(32)}  CalmOS-0.2.4-arm64.dmg",
        "${"02".repeat(32)}  CalmOS-Setup-0.2.4.exe",
        "$apkSha  $apk",
        "${"03".repeat(32)}  latest.yml",
    ).joinToString("\n", postfix = "\n")

    private fun manifest(json: String = release(), sums: String? = this.sums, sdk: Int = 36): UpdateManifest? =
        GitHubRelease.parse(json)?.manifest(sums, sdk)

    private val profileAssets = assets() + asset(profile28) + asset(profile31)
    private val profileSums = sums + "${"28".repeat(32)}  $profile28\n${"31".repeat(32)}  $profile31\n"

    @Test
    fun `picks the release APK among the other assets`() {
        val manifest = manifest()!!
        assertEquals("v0.0.89", manifest.tag)
        assertEquals("0.0.89", manifest.version)
        assertEquals(apk, manifest.apkName)
        assertEquals(52_000_000L, manifest.apkSize)
        assertEquals(apkSha, manifest.sha256)
        assertEquals(download + apk, manifest.apkUrl)
        assertTrue(manifest.notes.startsWith("## What's Changed"))
        assertEquals(download + "SHA256SUMS.txt", GitHubRelease.parse(release())!!.sumsUrl)
    }

    @Test
    fun `survives the round trip through Prefs`() {
        val manifest = manifest()!!
        assertEquals(manifest, UpdateManifest.parse(manifest.toJson().toString()))
    }

    @Test
    fun `picks the compile profile for the phone's Android version`() {
        fun profile(sdk: Int) = manifest(release(assets = profileAssets), profileSums, sdk)!!.profile
        val android9 = UpdateProfile("28".repeat(32), download + profile28)
        val android12 = UpdateProfile("31".repeat(32), download + profile31)
        assertNull(profile(27))
        assertEquals(android9, profile(28))
        assertEquals(android9, profile(30))
        assertEquals(android12, profile(31))
        assertEquals(android12, profile(36))
        val manifest = manifest(release(assets = profileAssets), profileSums)!!
        assertEquals(manifest, UpdateManifest.parse(manifest.toJson().toString()))
    }

    @Test
    fun `a missing or wrong compile profile never holds back the update`() {
        val plain = manifest()!!
        assertNull(plain.profile)
        // No hash for it, or two that differ.
        assertEquals(plain, manifest(release(assets = profileAssets), sums))
        assertEquals(plain, manifest(release(assets = profileAssets), profileSums + "${"cd".repeat(32)}  $profile31\n"))
        // Another build's, or one linked from elsewhere.
        listOf(
            asset("CalmOS-v0.0.89-1234567-release-api31.dm"),
            asset(profile31, url = "https://example.com/$profile31"),
        ).forEach {
            val sums = sums + "${"31".repeat(32)}  ${it.getString("name")}\n"
            assertEquals(plain, manifest(release(assets = assets() + it), sums))
        }
        // A profile's hash never stands in for the APK's.
        assertNull(manifest(release(assets = profileAssets), "${"31".repeat(32)}  $profile31\n"))
    }

    @Test
    fun `drafts and prereleases are skipped`() {
        assertNull(GitHubRelease.parse(release(draft = true)))
        assertNull(GitHubRelease.parse(release(prerelease = true)))
    }

    @Test
    fun `no hash for that exact APK means no update`() {
        assertNull(manifest(sums = null))
        assertNull(manifest(sums = ""))
        assertNull(manifest(sums = sums.lines().filterNot { it.endsWith(apk) }.joinToString("\n")))
        // A line for another build of the APK doesn't count.
        assertNull(manifest(sums = "$apkSha  CalmOS-v0.0.88-1234567-release.apk\n"))
        assertNull(manifest(sums = "$apkSha  $apk.part\n"))
        assertNull(manifest(sums = "${apkSha.dropLast(2)}  $apk\n"))
        // Two different hashes for one file: neither is trusted.
        assertNull(manifest(sums = "$apkSha  $apk\n${"cd".repeat(32)}  $apk\n"))
    }

    @Test
    fun `reads binary-mode and uppercase checksum lines`() {
        assertEquals(apkSha, manifest(sums = "$apkSha *$apk\n")!!.sha256)
        assertEquals(apkSha, manifest(sums = "${apkSha.uppercase()}  $apk\r\n")!!.sha256)
        assertEquals(apkSha, Sha256Sums.find("$apkSha  $apk\n$apkSha  $apk\n", apk))
    }

    @Test
    fun `a tag that isn't a release version means no update`() {
        assertNull(GitHubRelease.parse(release(tag = "0.0.89")))
        assertNull(GitHubRelease.parse(release(tag = "vnext")))
        assertNull(GitHubRelease.parse(release(tag = "development")))
        assertNull(GitHubRelease.parse(release(tag = "")))
        assertNull(GitHubRelease.parse(release(tag = "v0.0.89/../x")))
    }

    @Test
    fun `the APK must be the one release APK for this tag`() {
        assertNull(GitHubRelease.parse(release(assets = assets(asset("CalmOS-v0.0.88-09b47bd-release.apk")))))
        assertNull(GitHubRelease.parse(release(assets = assets(asset("CalmOS-v0.0.89-09b47bd-debug.apk")))))
        assertNull(GitHubRelease.parse(release(assets = assets(asset("CalmOS-v0.0.89-XYZ-release.apk")))))
        assertNull(GitHubRelease.parse(release(assets = assets() + asset("CalmOS-v0.0.89-1234567-release.apk"))))
        assertNull(GitHubRelease.parse(release(assets = assets().filterNot { it.getString("name") == apk })))
        assertNull(GitHubRelease.parse(release(assets = assets().filterNot { it.getString("name") == "SHA256SUMS.txt" })))
        assertNull(GitHubRelease.parse(release(assets = assets(asset(apk, size = 0)))))
    }

    @Test
    fun `links off this repo's release downloads are refused`() {
        listOf(
            "https://example.com/$apk",
            "http://github.com/vkpdeveloper/ftw/releases/download/v0.0.89/$apk",
            "https://github.com/someone/ftw/releases/download/v0.0.89/$apk",
            "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.89/other.apk",
            "https://github.com/vkpdeveloper/ftw/releases/download/../$apk",
            "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.89/x/$apk",
            "https://github.com/vkpdeveloper/ftw/releases/download/v0.0.89/$apk?x=1",
            "https://github.com.example.com/vkpdeveloper/ftw/releases/download/v0.0.89/$apk",
        ).forEach { url ->
            assertNull(url, GitHubRelease.parse(release(assets = assets(asset(apk, url = url)))))
        }
        val badSums = assets().map {
            if (it.getString("name") == "SHA256SUMS.txt") asset("SHA256SUMS.txt", url = "https://example.com/SHA256SUMS.txt") else it
        }
        assertNull(GitHubRelease.parse(release(assets = badSums)))
    }

    @Test
    fun `long notes are capped and missing notes are empty`() {
        assertEquals(GitHubRelease.NOTES_MAX, manifest(release(body = "x".repeat(5_000)))!!.notes.length)
        assertEquals("", manifest(release(body = null))!!.notes)
    }

    @Test
    fun `anything that isn't a release is ignored`() {
        assertNull(GitHubRelease.parse("""{"message":"Not Found"}"""))
        assertNull(GitHubRelease.parse("not json"))
        assertNull(GitHubRelease.parse(""))
        assertNull(GitHubRelease.parse(null))
    }

    @Test
    fun `GitHub's rate limit reads as try later`() {
        assertTrue(GitHubRelease.rateLimited(429, null, null))
        assertTrue(GitHubRelease.rateLimited(403, "0", null))
        assertTrue(GitHubRelease.rateLimited(403, "12", "60"))
        assertFalse(GitHubRelease.rateLimited(403, "12", null))
        assertFalse(GitHubRelease.rateLimited(404, "0", null))
        assertFalse(GitHubRelease.rateLimited(200, "0", null))
    }
}
