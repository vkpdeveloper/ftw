package com.vkpdeveloper.ftw.helper

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject

class TitleCache(context: Context) {

    private val prefs = Prefs(context)
    private val cacheSize = 100

    private val cache: MutableMap<String, String> = loadFromPrefs()

    private fun loadFromPrefs(): MutableMap<String, String> {
        val map = mutableMapOf<String, String>()
        try {
            val json = JSONObject(prefs.urlTitleCache)
            json.keys().forEach { key ->
                map[key] = json.getString(key)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return map
    }

    private fun saveToPrefs() {
        try {
            val json = JSONObject(cache)
            prefs.urlTitleCache = json.toString()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun get(url: String): String? {
        return cache[url]
    }

    fun put(url: String, title: String) {
        if (cache.size >= cacheSize) {
            val firstKey = cache.keys.firstOrNull()
            firstKey?.let { cache.remove(it) }
        }
        cache[url] = title
        saveToPrefs()
    }

    fun clear() {
        cache.clear()
        saveToPrefs()
    }
}
