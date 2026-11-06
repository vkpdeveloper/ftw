package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Relation
import android.provider.ContactsContract.Data
import com.vkpdeveloper.ftw.data.Prefs

/**
 * "Mom" to a real contact name: a name the user taught the assistant, a contact's
 * nickname, or a relation saved in Contacts (usually on the owner's own card,
 * "Priya, Mother").
 */
internal object ContactNames {
    /** Spoken relation words and the Contacts relation types they mean. */
    private val relations =
        mapOf(
            Relation.TYPE_MOTHER to listOf("mom", "mum", "mother", "mommy", "mummy", "mama", "ma", "amma", "मम्मी", "माँ", "मां", "अम्मा"),
            Relation.TYPE_FATHER to listOf("dad", "father", "daddy", "papa", "pa", "appa", "पापा", "पिताजी", "डैडी"),
            Relation.TYPE_SPOUSE to listOf("wife", "husband", "spouse", "पत्नी", "बीवी", "पति"),
            Relation.TYPE_PARTNER to listOf("partner", "girlfriend", "boyfriend"),
            Relation.TYPE_DOMESTIC_PARTNER to listOf("partner"),
            Relation.TYPE_BROTHER to listOf("brother", "bro", "भाई", "भैया"),
            Relation.TYPE_SISTER to listOf("sister", "sis", "बहन", "दीदी"),
            Relation.TYPE_CHILD to listOf("son", "daughter", "kid"),
            Relation.TYPE_MANAGER to listOf("boss", "manager"),
            Relation.TYPE_ASSISTANT to listOf("assistant"),
            Relation.TYPE_FRIEND to listOf("friend", "best friend"),
        )

    /** English words a user may teach with "my mom is Priya". */
    val teachable: Set<String> =
        relations.values.flatten().filter { word -> word.all { it in 'a'..'z' || it == ' ' } }.toSet()

    /** Compared after [VoiceMatcher.normalize], which also drops Devanagari vowel signs. */
    private val normalized = relations.mapValues { (_, words) -> words.map(VoiceMatcher::normalize).toSet() }

    internal fun spoken(query: String) = VoiceMatcher.normalize(query).removePrefix("my ").trim()

    fun isRelation(word: String) = normalized.values.any { word in it }

    internal fun typesFor(word: String): Set<Int> = normalized.filterValues { word in it }.keys

    /** Contact names [query] stands for, or empty when it is just a name. */
    fun lookup(context: Context, query: String): List<String> {
        val word = spoken(query)
        if (word.isBlank()) return emptyList()
        val names = mutableListOf<String>()
        Prefs(context).assistantContactNames[word]?.let(names::add)
        val types = typesFor(word)
        context.contentResolver
            .query(
                Data.CONTENT_URI,
                arrayOf(Data.MIMETYPE, Data.DISPLAY_NAME, Data.DATA1, Data.DATA2, Data.DATA3),
                "${Data.MIMETYPE} IN (?, ?)",
                arrayOf(Nickname.CONTENT_ITEM_TYPE, Relation.CONTENT_ITEM_TYPE),
                null,
            )
            ?.use { row ->
                while (row.moveToNext()) {
                    val value = row.getString(2).orEmpty()
                    if (value.isBlank()) continue
                    if (row.getString(0) == Nickname.CONTENT_ITEM_TYPE) {
                        if (VoiceMatcher.normalize(value) == word) row.getString(1)?.let(names::add)
                    } else {
                        val type = row.getInt(3)
                        val label = VoiceMatcher.normalize(row.getString(4).orEmpty())
                        if (type in types || (type == Relation.TYPE_CUSTOM && label == word)) names += value
                    }
                }
            }
        return names.distinct()
    }
}
