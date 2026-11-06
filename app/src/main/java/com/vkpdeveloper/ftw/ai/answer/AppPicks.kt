package com.vkpdeveloper.ftw.ai.answer

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Apps asked for in plain words (N27): "edit photos", "that train app". The
 * model names apps and kinds that could do it; the match against installed
 * apps happens here, so only the matches, never the app list, go back.
 */
object AppPicks {
    const val TOOL_NAME = "show_apps"
    private const val MAX = 3

    data class Pick(val label: String, val pkg: String)

    internal data class Installed(val label: String, val pkg: String, val kind: String?)

    /** Android's own app categories, by the words the model uses. */
    private val KINDS = mapOf(
        "photos" to ApplicationInfo.CATEGORY_IMAGE,
        "video" to ApplicationInfo.CATEGORY_VIDEO,
        "music" to ApplicationInfo.CATEGORY_AUDIO,
        "maps" to ApplicationInfo.CATEGORY_MAPS,
        "social" to ApplicationInfo.CATEGORY_SOCIAL,
        "news" to ApplicationInfo.CATEGORY_NEWS,
        "productivity" to ApplicationInfo.CATEGORY_PRODUCTIVITY,
        "games" to ApplicationInfo.CATEGORY_GAME,
    )

    fun definition(): JSONObject = JSONObject()
        .put("type", "function")
        .put("name", TOOL_NAME)
        .put(
            "description",
            "Show buttons for installed apps that do what the user describes, such as 'edit photos' or 'book a train'. " +
                "You can't see which apps are installed: give app names that could do it and the kinds that fit. " +
                "The result says how many were found on the phone.",
        )
        .put(
            "parameters",
            JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("names", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("maxItems", 8))
                        .put("kinds", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string").put("enum", JSONArray(KINDS.keys.toList())))),
                )
                .put("required", JSONArray().put("names").put("kinds"))
                .put("additionalProperties", false),
        )

    fun run(context: Context, arguments: String): List<Pick> {
        val args = runCatching { JSONObject(arguments) }.getOrNull() ?: return emptyList()
        fun list(key: String) = args.optJSONArray(key)?.let { array -> List(array.length()) { array.optString(it) } }.orEmpty()
        return pick(installed(context), list("names"), list("kinds"))
    }

    /** Name matches first, in the model's order, then apps of a fitting kind. */
    internal fun pick(installed: List<Installed>, names: List<String>, kinds: List<String>): List<Pick> {
        val wanted = names.map { it.trim().lowercase() }.filter { it.length >= 2 }
        val byName = wanted.flatMap { name -> installed.filter { it.label.lowercase().contains(name) } }
        val byKind = installed.filter { it.kind != null && it.kind in kinds }
        return (byName + byKind).distinctBy { it.pkg }.take(MAX).map { Pick(it.label, it.pkg) }
    }

    private fun installed(context: Context): List<Installed> {
        val pm = context.packageManager
        val kindOf = KINDS.entries.associate { (word, category) -> category to word }
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { info ->
                val app = info.activityInfo.applicationInfo
                val kind = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) kindOf[app.category] else null
                Installed(info.loadLabel(pm).toString(), info.activityInfo.packageName, kind)
            }
    }
}
