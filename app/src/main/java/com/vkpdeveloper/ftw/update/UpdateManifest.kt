package com.vkpdeveloper.ftw.update

import org.json.JSONObject

/**
 * The latest release, as the site's `GET /android/update` describes it. The
 * repo is private, so the site reads GitHub with its own token and [apkUrl]
 * is a site route that redirects to the APK.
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

    companion object {
        const val ENDPOINT = "https://ftw.ordinity.com/android/update"
        private val SHA256 = Regex("^[0-9a-f]{64}$")
        private val SAFE_NAME = Regex("^[A-Za-z0-9._-]+\\.apk$")

        fun parse(text: String?): UpdateManifest? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

        /**
         * Null unless every part is there and sane: a release version, an
         * `.apk` with a plain file name and a size, a 64-digit SHA-256 (a
         * release without one is never installed) and an https link.
         */
        fun fromJson(json: JSONObject): UpdateManifest? {
            val apk = json.optJSONObject("apk") ?: return null
            val version = json.optString("version").trim()
            if (UpdateVersion.parse(version) == null) return null
            val name = apk.optString("name")
            if (!SAFE_NAME.matches(name)) return null
            val size = apk.optLong("size", -1L)
            if (size <= 0L) return null
            val sha = if (apk.isNull("sha256")) "" else apk.optString("sha256").trim().lowercase()
            if (!SHA256.matches(sha)) return null
            val url = apk.optString("url").trim()
            if (!url.startsWith("https://") || url.length <= "https://".length) return null
            return UpdateManifest(
                tag = json.optString("tag").ifBlank { "v$version" },
                version = version,
                notes = json.optString("notes"),
                apkName = name,
                apkSize = size,
                sha256 = sha,
                apkUrl = url,
            )
        }
    }
}
