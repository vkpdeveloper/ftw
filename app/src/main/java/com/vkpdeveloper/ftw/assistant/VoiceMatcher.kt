package com.vkpdeveloper.ftw.assistant

import java.text.Normalizer
import java.util.Locale

/** Lexical similarity, not a probability that speech was understood correctly. */
internal object VoiceMatcher {
    fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKD)
            .lowercase(Locale.ROOT)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    fun score(query: String, name: String): Int {
        val a = normalize(query).take(160)
        val b = normalize(name).take(160)
        if (a.isBlank() || b.isBlank()) return 0
        if (a == b || a.replace(" ", "") == b.replace(" ", "")) return 100
        val words = b.split(' ')
        if (a in words) return 95
        if (a.length >= 2 && a == words.joinToString("") { it.take(1) }) return 90
        return similarity(a.replace(" ", ""), b.replace(" ", ""))
    }

    private fun similarity(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val row = IntArray(b.length + 1)
            row[0] = i + 1
            for (j in b.indices) {
                row[j + 1] =
                    minOf(
                        row[j] + 1,
                        previous[j + 1] + 1,
                        previous[j] + if (a[i] == b[j]) 0 else 1,
                    )
            }
            previous = row
        }
        return ((1.0 - previous[b.length].toDouble() / maxOf(a.length, b.length)) * 100).toInt()
    }
}
