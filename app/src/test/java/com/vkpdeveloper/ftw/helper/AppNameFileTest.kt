package com.vkpdeveloper.ftw.helper

import android.app.Application
import com.vkpdeveloper.ftw.helper.AppNameFile.Key
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppNameFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "app_names.json") }
    private val chat = Key("chat", "chat.Main", "/data/app/chat-1/base.apk", 1_800_000_000_123L)
    private val news = Key("news", "news.Main", "/data/app/news-1/base.apk", 0L)
    private val names = mapOf(chat to "Chat \"2\"", news to "समाचार 📰")
    private val none = emptyMap<Key, String>()

    private fun open(system: String = "system-1") = AppNameFile(file, system)

    @Test
    fun `names come back as they were written`() {
        open().write("en-IN,hi-IN", names)
        assertEquals(names, open().read("en-IN,hi-IN"))

        open().write("en-IN,hi-IN", names - news)
        assertEquals(names - news, open().read("en-IN,hi-IN"))
    }

    @Test
    fun `another language, system or format reads as no names`() {
        assertEquals(none, open().read("en-IN"))
        open().write("en-IN", names)
        assertEquals(none, open().read("hi-IN"))
        assertEquals(none, open("system-2").read("en-IN"))

        file.writeText(file.readText().replace("\"format\":1", "\"format\":0"))
        assertEquals(none, open().read("en-IN"))
    }

    @Test
    fun `a broken file reads as no names and can be written again`() {
        open().write("en-IN", names)
        val whole = file.readText()
        listOf("", "not json", "[]", whole.dropLast(20), whole.replace("1800000000123", "\"soon\"")).forEach { broken ->
            file.writeText(broken)
            assertEquals(broken, none, open().read("en-IN"))
        }
        open().write("en-IN", names)
        assertEquals(names, open().read("en-IN"))
    }

    @Test
    fun `only new and updated apps are loaded, and a name that could not be read is not kept`() {
        val moved = chat.copy(source = "/data/app/chat-2/base.apk")
        val redated = news.copy(modified = 5L)
        val locked = Key("locked", "locked.Main", "/mnt/locked.apk", 0L)
        val loaded = mutableListOf<Key>()
        val kept = HashMap<Key, String>()
        val shown = listOf(chat, news, moved, redated, locked).map { key ->
            AppNameFile.nameOf(key, names, kept) {
                loaded += key
                if (key == locked) key.activity else "New ${key.pkg}"
            }
        }
        assertEquals(listOf("Chat \"2\"", "समाचार 📰", "New chat", "New news", "locked.Main"), shown)
        assertEquals(listOf(moved, redated, locked), loaded)
        assertEquals(names + (moved to "New chat") + (redated to "New news"), kept)
    }
}
