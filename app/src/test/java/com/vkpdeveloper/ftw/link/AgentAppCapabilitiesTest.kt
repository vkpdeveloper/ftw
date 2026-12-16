package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.AgentAppCapabilities.Tag
import com.vkpdeveloper.ftw.link.AgentAppRecipes.Launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentAppCapabilitiesTest {
    private val pkg = "com.example.shop"

    private fun intent(attrs: Map<String, String>, vararg children: Tag) = Tag("intent", attrs, children.toList())
    private fun param(name: String, key: String, required: Boolean = false) =
        Tag("parameter", mapOf("name" to name, "key" to key) + if (required) mapOf("required" to "true") else emptyMap())
    private fun template(value: String) = Tag("url-template", mapOf("value" to value))
    private fun capability(name: String, vararg intents: Tag) = Tag("capability", mapOf("name" to name), intents.toList())

    private val search = capability(
        "actions.intent.GET_THING",
        intent(
            mapOf("action" to AgentAppRecipes.VIEW, "targetPackage" to pkg, "targetClass" to "$pkg.Search"),
            template("https://shop.example/search{?q}"),
            param("thing.name", "q", required = true),
        ),
    )

    private val feature = capability(
        "actions.intent.OPEN_APP_FEATURE",
        intent(mapOf("targetClass" to ".Main"), param("feature", "feature")),
    )

    private fun shortcut(feature: String) = Tag(
        "shortcut",
        mapOf("shortcutId" to feature),
        listOf(Tag("capability-binding", mapOf("key" to "actions.intent.OPEN_APP_FEATURE"), listOf(Tag("parameter-binding", mapOf("key" to "feature", "value" to feature))))),
    )

    private fun root(vararg children: Tag) = Tag("shortcuts", emptyMap(), children.toList())

    @Test
    fun `search and feature capabilities are read with their params`() {
        val caps = AgentAppCapabilities.parse(root(search, feature, shortcut("Orders"), shortcut("Cart")), pkg)
        assertEquals(listOf("c.actions.intent.GET_THING", "c.actions.intent.OPEN_APP_FEATURE"), caps.map { it.id })
        assertEquals("Search in the app", caps[0].label)
        assertEquals(listOf("thing.name"), caps[0].params.map { it.name })
        assertTrue(caps[0].params[0].required)
        assertEquals("One of: Orders, Cart", caps[1].params.single().about)
        assertEquals("$pkg.Main", caps[1].targets.single().cls)
    }

    @Test
    fun `ones that send, pay, order or call, custom ones and other apps' are left out`() {
        val caps = AgentAppCapabilities.parse(
            root(
                capability("actions.intent.CREATE_MESSAGE", intent(mapOf("targetClass" to "$pkg.Send"))),
                capability("actions.intent.CREATE_MONEY_TRANSFER", intent(mapOf("targetClass" to "$pkg.Pay"))),
                capability("actions.intent.ORDER_MENU_ITEM", intent(mapOf("targetClass" to "$pkg.Order"))),
                capability("custom.actions.intent.DO_IT", intent(mapOf("targetClass" to "$pkg.Do"))),
                capability("actions.intent.GET_ORDER", intent(mapOf("targetPackage" to "com.other", "targetClass" to "com.other.X"))),
                capability("actions.intent.GET_OFFER", intent(emptyMap(), template("file:///sdcard/x{?q}"))),
            ),
            pkg,
        )
        assertTrue(caps.isEmpty())
        assertFalse(AgentAppCapabilities.allowed("actions.intent.CREATE_CALL"))
        assertTrue(AgentAppCapabilities.allowed("actions.intent.GET_NEWS_ARTICLE"))
    }

    @Test
    fun `a url template is filled with the values, encoded`() {
        val cap = AgentAppCapabilities.parse(root(search), pkg).single()
        assertEquals(
            Launch(AgentAppRecipes.VIEW, "https://shop.example/search?q=red%20shoes", pkg, cls = "$pkg.Search"),
            AgentAppCapabilities.launch(cap, mapOf("thing.name" to "red shoes")),
        )
        try {
            AgentAppCapabilities.launch(cap, emptyMap())
            fail("taken without its required param")
        } catch (e: LinkError) {
            assertEquals("Give thing.name", e.message)
        }
    }

    @Test
    fun `without a template the values go as extras to the app's own screen`() {
        val cap = AgentAppCapabilities.parse(root(feature), pkg).single()
        assertEquals(Launch(AgentAppRecipes.VIEW, pkg = pkg, cls = "$pkg.Main", extras = mapOf("feature" to "Orders")), AgentAppCapabilities.launch(cap, mapOf("feature" to "Orders")))
    }

    @Test
    fun `templates take the forms App Actions use`() {
        val values = mapOf("a" to "x y", "b" to "1")
        assertEquals("app://p/x%20y?b=1", AgentAppCapabilities.fill("app://p/{a}{?b,c}", values))
        assertEquals("app://p?a=x%20y&b=1", AgentAppCapabilities.fill("app://p{?a}{&b}", values))
        assertEquals("app://p", AgentAppCapabilities.fill("app://p{?c}", values))
        assertEquals("app://p#1", AgentAppCapabilities.fill("app://p{#b}", values))
    }
}
