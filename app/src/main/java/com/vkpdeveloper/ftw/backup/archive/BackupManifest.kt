package com.vkpdeveloper.ftw.backup.archive

import org.json.JSONArray
import org.json.JSONObject

/**
 * `manifest.json` — the first entry in every archive.
 *
 * [version] and [encryption] are *gates*, not decoration: an archive written by
 * a future FTW, or one encrypted with a scheme this build doesn't know, is
 * refused outright rather than half-applied. That is what lets a passphrase mode
 * be added later without breaking this format.
 *
 * [counts] is display-only — never used for logic. It exists so the restore
 * picker can say "3 habits, 1180 transactions" before the user commits to
 * overwriting their device.
 */
data class BackupManifest(
    val version: Int,
    val createdAt: Long,
    val appVersionCode: Int,
    val appVersionName: String,
    val applicationId: String,
    val deviceModel: String,
    val androidSdk: Int,
    val encryption: String,
    val counts: Map<String, Int>,
    val entries: List<Entry>,
) {
    data class Entry(val path: String, val size: Long, val sha256: String)

    fun toJson(): String = JSONObject()
        .put("version", version)
        .put("createdAt", createdAt)
        .put("appVersionCode", appVersionCode)
        .put("appVersionName", appVersionName)
        .put("applicationId", applicationId)
        .put("deviceModel", deviceModel)
        .put("androidSdk", androidSdk)
        .put("encryption", encryption)
        .put("counts", JSONObject().apply { counts.forEach { (key, value) -> put(key, value) } })
        .put(
            "entries",
            JSONArray().apply {
                entries.forEach {
                    put(
                        JSONObject()
                            .put("path", it.path)
                            .put("size", it.size)
                            .put("sha256", it.sha256),
                    )
                }
            },
        )
        .toString(2)

    /** Human summary for the restore picker, e.g. "3 habits · 1180 transactions". */
    fun summary(): String = listOfNotNull(
        counts["habits"]?.takeIf { it > 0 }?.let { "$it habit${plural(it)}" },
        counts["transactions"]?.takeIf { it > 0 }?.let { "$it transaction${plural(it)}" },
        counts["tasks"]?.takeIf { it > 0 }?.let { "$it task${plural(it)}" },
        counts["conversations"]?.takeIf { it > 0 }?.let { "$it chat${plural(it)}" },
    ).joinToString(" · ").ifBlank { "Settings only" }

    private fun plural(count: Int) = if (count == 1) "" else "s"

    companion object {
        const val FILE_NAME = "manifest.json"

        /** Format this build writes, and the newest it can read. */
        const val CURRENT_VERSION = 1

        const val ENCRYPTION_NONE = "none"

        fun fromJson(text: String): BackupManifest {
            val json = JSONObject(text)
            val countsJson = json.optJSONObject("counts") ?: JSONObject()
            val counts = countsJson.keys().asSequence().associateWith { countsJson.optInt(it) }
            val entriesJson = json.optJSONArray("entries") ?: JSONArray()
            val entries = (0 until entriesJson.length()).map { index ->
                val entry = entriesJson.getJSONObject(index)
                Entry(
                    path = entry.getString("path"),
                    size = entry.optLong("size"),
                    sha256 = entry.optString("sha256"),
                )
            }
            return BackupManifest(
                version = json.optInt("version", 0),
                createdAt = json.optLong("createdAt"),
                appVersionCode = json.optInt("appVersionCode"),
                appVersionName = json.optString("appVersionName"),
                applicationId = json.optString("applicationId"),
                deviceModel = json.optString("deviceModel"),
                androidSdk = json.optInt("androidSdk"),
                encryption = json.optString("encryption", ENCRYPTION_NONE),
                counts = counts,
                entries = entries,
            )
        }
    }
}

/** Thrown when an archive cannot be restored by this build. Never partial. */
class IncompatibleBackupException(message: String) : Exception(message)
