package com.vkpdeveloper.ftw.update

import org.json.JSONObject

/**
 * The latest release, as the updater keeps it between checks. Built from
 * GitHub's own answer ([GitHubRelease]) plus the release's SHA256SUMS.txt;
 * [apkUrl] is the release asset itself on github.com.
 */
data class UpdateManifest(
    val tag: String,
    val version: String,
    val notes: String,
    val apkName: String,
    val apkSize: Long,
    /** Lowercase hex. Every download is checked against it before Android sees it. */
    val sha256: String,
    val apkUrl: String,
    val profile: UpdateProfile?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("tag", tag)
        .put("version", version)
        .put("notes", notes)
        .put(
            "apk",
            JSONObject()
                .put("name", apkName)
                .put("size", apkSize)
                .put("sha256", sha256)
                .put("url", apkUrl),
        )
        .put("profile", profile?.let { JSONObject().put("sha256", it.sha256).put("url", it.url) })

    companion object {
        private val SHA256 = Regex("^[0-9a-f]{64}$")
        private val SAFE_NAME = Regex("^[A-Za-z0-9._-]+\\.apk$")

        /** What [toJson] wrote, if it still passes [checked]; null otherwise. */
        fun parse(text: String?): UpdateManifest? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

        fun fromJson(json: JSONObject): UpdateManifest? {
            val apk = json.optJSONObject("apk") ?: return null
            val version = json.optString("version").trim()
            return checked(
                tag = json.optString("tag").ifBlank { "v$version" },
                version = version,
                notes = json.optString("notes"),
                apkName = apk.optString("name"),
                apkSize = apk.optLong("size", -1L),
                sha256 = if (apk.isNull("sha256")) "" else apk.optString("sha256").trim().lowercase(),
                apkUrl = apk.optString("url").trim(),
                profile = json.optJSONObject("profile")?.let { UpdateProfile(it.optString("sha256"), it.optString("url")) },
            )
        }

        /**
         * Null unless every part is there and sane: a release version, an
         * `.apk` with a plain file name and a size, a 64-digit SHA-256 (a
         * release without one is never installed) and a download link on
         * this repo's GitHub releases. Only [profile] may be missing or wrong:
         * it is left out and the update stands.
         */
        internal fun checked(
            tag: String,
            version: String,
            notes: String,
            apkName: String,
            apkSize: Long,
            sha256: String,
            apkUrl: String,
            profile: UpdateProfile?,
        ): UpdateManifest? {
            if (UpdateVersion.parse(version) == null) return null
            if (!SAFE_NAME.matches(apkName)) return null
            if (apkSize <= 0L) return null
            if (!SHA256.matches(sha256)) return null
            if (!GitHubRelease.isDownload(apkUrl, apkName)) return null
            val usableProfile = profile?.takeIf {
                val name = it.url.substringAfterLast('/')
                SHA256.matches(it.sha256) && name.endsWith(".dm") && GitHubRelease.isDownload(it.url, name)
            }
            return UpdateManifest(tag, version, notes, apkName, apkSize, sha256, apkUrl, usableProfile)
        }
    }
}

/**
 * The APK's compile profile (`.dm`) for this phone's Android version. Android
 * only compiles the app while installing it if this comes along; the copy
 * inside the APK is not read until the app runs.
 */
data class UpdateProfile(val sha256: String, val url: String)
