package com.vkpdeveloper.ftw.hiddenapps

object HiddenAppOpenGate {
    const val MIN_REASON_CHARACTERS = 15
    const val MIN_REASON_WORDS = 10

    fun nameMatches(input: String, appLabel: String): Boolean = input == appLabel

    fun reasonWordCount(reason: String): Int = Regex("""\S+""").findAll(reason).count()

    fun reasonIsLongEnough(reason: String): Boolean =
        reason.length >= MIN_REASON_CHARACTERS && reasonWordCount(reason) >= MIN_REASON_WORDS

    fun canOpen(appLabel: String, typedName: String, reason: String): Boolean =
        nameMatches(typedName, appLabel) && reasonIsLongEnough(reason)
}
