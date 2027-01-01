package com.vkpdeveloper.ftw.helper

import android.os.Build
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The names Android gave the launcher apps, kept between starts because reading one opens that app's package.
 * Only names, never the list: home drops the slot of an app the list lacks, so an old list could lose one for good.
 *
 * [system] is part of what must match, since a system update can rename its own apps without moving or redating them.
 */
internal class AppNameFile(file: File, private val system: String = Build.FINGERPRINT) {
    /** One activity of one installed package file, the same in every profile. An update moves or redates [source]. */
    data class Key(val pkg: String, val activity: String, val source: String, val modified: Long)

    private val file = AtomicFile(file)

    /** The names last written in [languages]. Empty when there are none or the file can't be used. */
    fun read(languages: String): Map<Key, String> = runCatching {
        val json = JSONObject(file.readFully().decodeToString())
        val usable = json.getInt("format") == FORMAT &&
            json.getString("system") == system &&
            json.getString("languages") == languages
        val names = if (usable) json.getJSONArray("names") else JSONArray()
        (0 until names.length()).associate { i ->
            val entry = names.getJSONArray(i)
            Key(entry.getString(0), entry.getString(1), entry.getString(2), entry.getLong(3)) to entry.getString(4)
        }
    }.getOrDefault(emptyMap())

    fun write(languages: String, names: Map<Key, String>) {
        val out = runCatching { file.startWrite() }.getOrNull() ?: return
        runCatching {
            val entries = JSONArray()
            names.forEach { (key, name) ->
                entries.put(JSONArray().put(key.pkg).put(key.activity).put(key.source).put(key.modified).put(name))
            }
            val json = JSONObject()
                .put("format", FORMAT)
                .put("system", system)
                .put("languages", languages)
                .put("names", entries)
            out.write(json.toString().toByteArray())
            file.finishWrite(out)
        }.onFailure { file.failWrite(out) }
    }

    companion object {
        private const val FORMAT = 1

        /** The name of [key] from [known], or else from [load]. It is added to [names] when it may be kept. */
        fun nameOf(key: Key, known: Map<Key, String>, names: MutableMap<Key, String>, load: () -> String): String {
            val name = known[key] ?: load()
            // An app whose name can't be read right now goes by its activity or package, which must not stick.
            if (name != key.activity && name != key.pkg) names[key] = name
            return name
        }
    }
}
