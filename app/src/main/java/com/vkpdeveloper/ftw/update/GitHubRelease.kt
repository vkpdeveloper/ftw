package com.vkpdeveloper.ftw.update

import org.json.JSONObject

/**
 * The latest release as GitHub's API describes it ([LATEST]), before its
 * SHA256SUMS.txt is read: the full-build APK and where the checksum file is.
 * The repo is public, so the phone reads GitHub directly, with no token.
 */
data class GitHubRelease(
    val tag: String,
    val version: String,
    val notes: String,
    val apkName: String,
    val apkSize: Long,
    val apkUrl: String,
    val sumsUrl: String,
    /** Links to the APK's compile profiles, by the first API level each is for. */
    val profileUrls: Map<Int, String>,
) {
    /**
     * The manifest for a phone on API level [sdk], once [sums] (the release's
     * SHA256SUMS.txt) gives this exact APK a hash. Null otherwise: nothing is
     * installed without one.
     */
    fun manifest(sums: String?, sdk: Int): UpdateManifest? {
        val sha = Sha256Sums.find(sums, apkName) ?: return null
        return UpdateManifest.checked(tag, version, notes, apkName, apkSize, sha, apkUrl, profile(sums, sdk))
    }

    private fun profile(sums: String?, sdk: Int): UpdateProfile? {
        val url = profileUrls.filterKeys { it <= sdk }.maxByOrNull { it.key }?.value ?: return null
        val sha = Sha256Sums.find(sums, url.substringAfterLast('/')) ?: return null
        return UpdateProfile(sha, url)
    }

    companion object {
        /** The newest release that is neither a draft nor a prerelease. */
        const val LATEST = "https://api.github.com/repos/vkpdeveloper/ftw/releases/latest"

        /** Every asset link the updater follows starts here. */
        const val DOWNLOAD_PREFIX = "https://github.com/vkpdeveloper/ftw/releases/download/"

        const val SUMS_NAME = "SHA256SUMS.txt"

        /** Release notes past this many characters are cut; the phone shows a short list. */
        const val NOTES_MAX = 4000

        private val TAG = Regex("^v[0-9][A-Za-z0-9._-]*$")
        private val PATH_PART = Regex("^[A-Za-z0-9._-]+$")

        fun parse(text: String?): GitHubRelease? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

        /**
         * Null unless it is a published release (no draft or prerelease)
         * tagged with a release version, holding exactly one release APK for
         * that version (`CalmOS-v<version>-<commit>-release.apk`) with a size,
         * and SHA256SUMS.txt, both on this repo's release downloads.
         */
        fun fromJson(json: JSONObject): GitHubRelease? {
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null
            val tag = json.optString("tag_name").trim()
            if (!TAG.matches(tag)) return null
            val version = tag.removePrefix("v")
            if (UpdateVersion.parse(version) == null) return null
            val apkPattern = Regex("^CalmOS-" + Regex.escape("v$version") + "-[0-9a-f]+-release\\.apk$")
            val assets = json.optJSONArray("assets") ?: return null
            val apks = mutableListOf<JSONObject>()
            val sums = mutableListOf<JSONObject>()
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                when {
                    apkPattern.matches(name) -> apks.add(asset)
                    name == SUMS_NAME -> sums.add(asset)
                }
            }
            val apk = apks.singleOrNull() ?: return null
            val sum = sums.singleOrNull() ?: return null
            val apkName = apk.optString("name")
            val apkSize = apk.optLong("size", -1L)
            if (apkSize <= 0L) return null
            val apkUrl = apk.optString("browser_download_url").trim()
            val sumsUrl = sum.optString("browser_download_url").trim()
            if (!isDownload(apkUrl, apkName) || !isDownload(sumsUrl, SUMS_NAME)) return null
            val profilePattern = Regex("^" + Regex.escape(apkName.removeSuffix(".apk")) + "-api([0-9]{2})\\.dm$")
            val profileUrls = mutableMapOf<Int, String>()
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                val api = profilePattern.matchEntire(name)?.groupValues?.get(1)?.toInt() ?: continue
                val url = asset.optString("browser_download_url").trim()
                if (isDownload(url, name)) profileUrls[api] = url
            }
            val body = if (json.isNull("body")) "" else json.optString("body")
            return GitHubRelease(
                tag = tag,
                version = version,
                notes = body.take(NOTES_MAX),
                apkName = apkName,
                apkSize = apkSize,
                apkUrl = apkUrl,
                sumsUrl = sumsUrl,
                profileUrls = profileUrls,
            )
        }

        /** [url] is `<DOWNLOAD_PREFIX><tag>/<name>`, with plain path parts and nothing after. */
        fun isDownload(url: String, name: String): Boolean {
            if (!url.startsWith(DOWNLOAD_PREFIX)) return false
            val parts = url.removePrefix(DOWNLOAD_PREFIX).split('/')
            if (parts.size != 2 || parts.any { !PATH_PART.matches(it) || it == "." || it == ".." }) return false
            return parts[1] == name
        }

        /** GitHub asking us to slow down: a 429, or a 403 with no requests left or a Retry-After. */
        fun rateLimited(code: Int, remaining: String?, retryAfter: String?): Boolean =
            code == 429 || (code == 403 && (remaining?.trim() == "0" || !retryAfter.isNullOrBlank()))
    }
}

/** SHA256SUMS.txt from `sha256sum`: `<hex>  <name>` per line, or `<hex> *<name>` in binary mode. */
object Sha256Sums {
    private val LINE = Regex("^([0-9a-fA-F]{64}) [ *](.+)$")

    /** The lowercase SHA-256 [sums] lists for exactly [name]; null when it lists none, or two that differ. */
    fun find(sums: String?, name: String): String? {
        if (sums.isNullOrEmpty()) return null
        return sums.lineSequence()
            .mapNotNull { LINE.matchEntire(it.trim()) }
            .filter { it.groupValues[2] == name }
            .map { it.groupValues[1].lowercase() }
            .distinct()
            .toList()
            .singleOrNull()
    }
}
