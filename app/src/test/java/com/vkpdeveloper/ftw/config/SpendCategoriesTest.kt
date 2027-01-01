package com.vkpdeveloper.ftw.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpendCategoriesTest {
    private val json = JSONObject(
        """{"categories":["Food","Cabs"],"merchantCategories":{"uber":"Cabs","Swiggy":"Food"}}""",
    )

    @Test
    fun `one read gives the categories and the one saved for the shop`() {
        assertEquals(
            AppConfigStore.SpendCategories(listOf("Food", "Cabs"), "Cabs"),
            AppConfigStore.spendCategories(json, " Uber "),
        )
        assertEquals("Food", AppConfigStore.spendCategories(json, "swiggy").forMerchant)
    }

    @Test
    fun `an unknown or blank shop has no saved category`() {
        assertNull(AppConfigStore.spendCategories(json, "Zomato").forMerchant)
        assertNull(AppConfigStore.spendCategories(json, " ").forMerchant)
    }

    @Test
    fun `an empty list falls back to the default categories and keeps the saved one`() {
        val empty = JSONObject("""{"categories":[],"merchantCategories":{"uber":"Travel"}}""")
        assertEquals(
            AppConfigStore.SpendCategories(AppConfig.DEFAULT_CATEGORIES, "Travel"),
            AppConfigStore.spendCategories(empty, "Uber"),
        )
    }
}
