package com.vkpdeveloper.ftw.people

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.chatgpt.memory.MemoryRepository
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SheetField
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.launch

/**
 * N68: small facts about a person, kept as one memory entry per contact
 * (`person_<number>` in memory.md), so chat and the assistant know them too.
 */
object PeopleNotes {
    private const val SEPARATOR = "; "

    fun key(phone: String): String? = phone.filter(Char::isDigit).takeLast(10).takeIf { it.length >= 5 }?.let { "person_$it" }

    fun split(answer: String): List<String> = answer.split(SEPARATOR).map { it.trim() }.filter { it.isNotBlank() }

    fun join(notes: List<String>): String = notes.joinToString(SEPARATOR) { it.replace(";", ",").trim() }

    suspend fun load(context: Context, contact: SearchResult.Contact): List<String> {
        val key = key(contact.phoneNumber) ?: return emptyList()
        return MemoryRepository(context).recall(key, 20).firstOrNull { it.key == key }?.let { split(it.answer) }.orEmpty()
    }

    suspend fun save(context: Context, contact: SearchResult.Contact, notes: List<String>) {
        val key = key(contact.phoneNumber) ?: return
        val repo = MemoryRepository(context)
        if (notes.isEmpty()) repo.forget(key) else repo.remember(key, "Notes about ${contact.name}", join(notes))
    }
}

/** The long-press sheet on a contact in the drawer: notes as lines (tap one for Remove) and Add note. */
@Composable
fun PeopleNotesSheet(contact: SearchResult.Contact, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notes by remember { mutableStateOf(emptyList<String>()) }
    var draft by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(contact.phoneNumber) { notes = runCatching { PeopleNotes.load(context, contact) }.getOrDefault(emptyList()) }
    fun update(next: List<String>) {
        scope.launch {
            runCatching { PeopleNotes.save(context, contact, next) }
                .onSuccess { notes = next }
                .onFailure { context.showToast("Pick your ftw folder in Settings first") }
        }
    }
    FtwSheet(onDismiss = onDismiss, title = contact.name) {
        if (notes.isEmpty()) SheetText("Things to remember about ${contact.name.substringBefore(' ')}.")
        notes.forEach { note ->
            SheetAction(note, onClick = { picked = if (picked == note) null else note })
            if (picked == note) {
                SheetAction("Remove this note", onClick = {
                    update(notes - note)
                    picked = null
                })
            }
        }
        Spacer(Modifier.height(8.dp))
        SheetField(draft, { draft = it }, hint = "Add note")
        SolidButton("Add note", onClick = {
            val text = draft.trim()
            if (text.isNotEmpty()) {
                update(notes + text)
                draft = ""
            }
        })
    }
}
