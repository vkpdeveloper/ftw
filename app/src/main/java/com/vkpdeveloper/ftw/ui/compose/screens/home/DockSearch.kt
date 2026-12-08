package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

class DockSearchField(val hint: String, val query: MutableState<String>)

/**
 * A Settings page can borrow the dock's search pill as its own search field,
 * so the page needs no search box of its own. Home shows [field] in the pill
 * while Settings is the current view.
 */
object DockSearch {
    var field by mutableStateOf<DockSearchField?>(null)
        private set

    /** Lends the pill to the caller for as long as it is composed; returns what is typed in it. */
    @Composable
    fun remember(hint: String): MutableState<String> {
        val query = rememberSaveable { mutableStateOf("") }
        DisposableEffect(hint, query) {
            val lent = DockSearchField(hint, query)
            field = lent
            onDispose { if (field == lent) field = null }
        }
        return query
    }
}
