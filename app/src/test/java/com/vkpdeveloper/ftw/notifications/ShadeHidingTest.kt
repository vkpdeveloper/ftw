package com.vkpdeveloper.ftw.notifications

import com.vkpdeveloper.ftw.notifications.DndHiding.Shown
import org.junit.Assert.assertEquals
import org.junit.Test

class ShadeHidingTest {
    private val own = "com.vkpdeveloper.ftw"

    private fun shown(
        key: String,
        pkg: String = "com.chat",
        groupKey: String? = null,
        isSummary: Boolean = false,
        isAutoSummary: Boolean = false,
        sticky: Boolean = false,
        showsCode: Boolean = false,
    ) = Shown(key, pkg, groupKey, isSummary, isAutoSummary, sticky, false, false, showsCode, emptyList(), 0L, false)

    private fun hide(vararg shown: Shown) = ShadeHiding.decide(shown.toList(), own)

    @Test
    fun `ongoing, own, code and automatic summary notifications stay`() {
        assertEquals(
            listOf("chat"),
            hide(
                shown("chat"),
                shown("music", sticky = true),
                shown("ftw", pkg = own),
                shown("code", pkg = "com.sms", showsCode = true),
                shown("auto", isAutoSummary = true),
            ),
        )
    }

    @Test
    fun `a summary stays while one of its children has to`() {
        assertEquals(
            listOf("a"),
            hide(
                shown("sum", pkg = "com.sms", groupKey = "g", isSummary = true),
                shown("a", pkg = "com.sms", groupKey = "g"),
                shown("b", pkg = "com.sms", groupKey = "g", showsCode = true),
            ),
        )
        assertEquals(
            listOf("sum", "a"),
            hide(shown("sum", groupKey = "g", isSummary = true), shown("a", groupKey = "g")),
        )
    }
}
