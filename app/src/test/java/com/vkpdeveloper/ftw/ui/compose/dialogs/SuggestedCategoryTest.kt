package com.vkpdeveloper.ftw.ui.compose.dialogs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SuggestedCategoryTest {
    private val categories = listOf("Food", "Travel", "Shopping", "Other")

    @Test
    fun `an unknown shop starts with no category picked`() {
        assertNull(suggestedCategory(categories, mapped = null, merchant = "Uber"))
    }

    @Test
    fun `a shop seen before starts on its saved category`() {
        assertEquals("Travel", suggestedCategory(categories, mapped = "Travel", merchant = "Uber"))
    }

    @Test
    fun `a saved category that no longer exists is not a guess`() {
        assertNull(suggestedCategory(categories, mapped = "Cabs", merchant = "Uber"))
    }

    @Test
    fun `a typed spend named after a category starts on it`() {
        assertEquals("Food", suggestedCategory(categories, mapped = null, merchant = " food "))
    }
}
