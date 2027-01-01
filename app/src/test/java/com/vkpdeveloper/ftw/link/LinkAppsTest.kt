package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.LinkApps.NameKey
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkAppsTest {
    private val chat = NameKey("chat", "chat.Main", "/data/app/chat-1/base.apk", "en-IN")
    private val mail = NameKey("mail", "mail.Main", "/data/app/mail-1/base.apk", "en-IN")
    private val loaded = mutableListOf<String>()

    private fun names(vararg apps: Pair<NameKey, String>): List<String> {
        loaded.clear()
        return LinkApps.names(mapOf(*apps)) { name -> name.also { loaded += it } }.values.toList()
    }

    @Test
    fun `a second list loads no names and is the same`() {
        assertEquals(listOf("Mail", "Chat"), names(mail to "Mail", chat to "Chat"))
        assertEquals(listOf("Mail", "Chat"), names(mail to "Mail", chat to "Chat"))
        assertEquals(emptyList<String>(), loaded)
    }

    @Test
    fun `an updated app, another activity and another language load again`() {
        names(mail to "Mail", chat to "Chat")
        val updated = chat.copy(source = "/data/app/chat-2/base.apk")
        assertEquals(listOf("Mail", "Chat 2"), names(mail to "Mail", updated to "Chat 2"))
        assertEquals(listOf("Chat 2"), loaded)
        assertEquals(listOf("Mail", "Chat Pro"), names(mail to "Mail", updated.copy(activity = "chat.Pro") to "Chat Pro"))
        assertEquals(listOf("Chat Pro"), loaded)
        assertEquals(listOf("Post"), names(mail.copy(languages = "de-DE") to "Post"))
        assertEquals(listOf("Post"), loaded)
    }

    @Test
    fun `an app that is gone is forgotten`() {
        names(mail to "Mail", chat to "Chat")
        names(mail to "Mail")
        names(mail to "Mail", chat to "Chat")
        assertEquals(listOf("Chat"), loaded)
    }

    @Test
    fun `an app that had no readable name is asked again`() {
        assertEquals(listOf("chat.Main"), names(chat.copy(source = "/data/app/chat-3/base.apk") to "chat.Main"))
        assertEquals(listOf("Chat"), names(chat.copy(source = "/data/app/chat-3/base.apk") to "Chat"))
    }
}
