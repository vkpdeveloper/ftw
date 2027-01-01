package com.vkpdeveloper.ftw.link

import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkNotifHistoryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val file get() = File(context.noBackupFilesDir, "notif_history.jsonl")

    @Before
    fun fresh() {
        LinkNotifHistory.clear(context)
    }

    private fun builder() = NotificationCompat.Builder(context, "c").setSmallIcon(android.R.drawable.ic_dialog_info)
    private fun read(n: Notification) = NotifReader.read("key", "com.example.chat", "Chat", 1_000, n)
    private fun JSONObject.texts(list: String = "messages") = getJSONArray(list).let { a -> (0 until a.length()).map { a.optJSONObject(it)?.getString("text") ?: a.getString(it) } }

    @Test
    fun `the long text is read, with the short one when it says something else`() {
        val body = "The whole mail, " + "line after line. ".repeat(40)
        val both = read(builder().setContentTitle("Asha").setContentText("Lunch on Friday").setStyle(NotificationCompat.BigTextStyle().bigText(body)).build())!!
        assertEquals("Lunch on Friday\n${body.trim()}", both.getString("text"))
        val one = read(builder().setContentTitle("Asha").setContentText("The whole mail…").setStyle(NotificationCompat.BigTextStyle().bigText(body)).build())!!
        assertEquals(body.trim(), one.getString("text"))
        val blank = read(builder().setContentTitle("Asha").setContentText("Short").setStyle(NotificationCompat.BigTextStyle().bigText(" ")).build())!!
        assertEquals("Short", blank.getString("text"))
    }

    @Test
    fun `every message of a long group chat is read, not only the last ten`() {
        val me = Person.Builder().setName("Me").setKey("me").build()
        val style = NotificationCompat.MessagingStyle(me).setConversationTitle("Family").setGroupConversation(true)
        val people = listOf("Mom", "Dad").map { Person.Builder().setName(it).setKey(it).build() }
        for (i in 1..20) style.addMessage("Message $i", i.toLong(), people[i % 2])
        style.addMessage("My answer", 21, null as Person?)
        style.addHistoricMessage(NotificationCompat.MessagingStyle.Message("Before all that", 0, people[0]))
        val json = read(builder().setStyle(style).build())!!
        assertEquals(listOf("Before all that") + (1..20).map { "Message $it" } + "My answer", json.texts())
        val first = json.getJSONArray("messages").getJSONObject(1)
        assertEquals("Dad", first.getString("sender"))
        assertEquals(1, first.getLong("time"))
        assertTrue(json.getJSONArray("messages").getJSONObject(21).getBoolean("me"))
        assertEquals("Family", json.getJSONObject("conversation").getString("title"))
        assertTrue(json.getJSONObject("conversation").getBoolean("group"))
    }

    @Test
    fun `each line of a bundle is read`() {
        val style = NotificationCompat.InboxStyle().addLine("Asha: ok").addLine("Sam: lunch?").setSummaryText("work@example.com")
        val json = read(builder().setContentTitle("2 new messages").setCategory("msg").setStyle(style).build())!!
        assertEquals(listOf("Asha: ok", "Sam: lunch?"), json.texts("lines"))
        assertEquals("work@example.com", json.getString("subText"))
        assertEquals("msg", json.getString("category"))
    }

    @Test
    fun `one with a layout of its own gives the words for reading aloud, one with none gives nothing`() {
        assertEquals("Your cab is here", read(builder().setTicker("Your cab is here").build())!!.getString("text"))
        assertNull(read(builder().build()))
    }

    @Test
    fun `a sign-in code is hidden before anything is kept`() {
        val json = read(builder().setContentTitle("BANK").setContentText("482-913 is your OTP for login. 482913 is valid for 10 minutes").build())!!
        assertEquals("${NotifReader.CODE_MASK} is your OTP for login. ${NotifReader.CODE_MASK} is valid for 10 minutes", json.getString("text"))
        assertTrue(json.getBoolean("codeHidden"))
        val order = read(builder().setContentTitle("Shop").setContentText("Your order 482913 has shipped").build())!!
        assertEquals("Your order 482913 has shipped", order.getString("text"))
        assertFalse(order.has("codeHidden"))
    }

    private fun value(key: String, text: String) = JSONObject().put("key", key).put("pkg", "com.example.chat").put("title", "Priya").put("text", text)
    private fun ask(computer: String, had: JSONObject? = null) =
        LinkNotifHistory.answer(context, computer, JSONObject().apply { had?.let { put("log", it.getString("log")).put("after", it.getLong("last")) } })

    @Test
    fun `a computer gets what came while it was away, once, and then it is gone from the phone`() {
        val first = ask("mac")
        assertEquals(0, first.getJSONArray("items").length())
        LinkNotifHistory.store(context, value("a", "Gone soon"))
        LinkNotifHistory.store(context, value("a", "This message was deleted"))
        // CalmOS was closed meanwhile.
        LinkNotifHistory.reopen()
        val page = ask("mac", first)
        assertEquals(listOf("Gone soon", "This message was deleted"), page.texts("items"))
        // It never said it kept them: they come again.
        assertEquals(2, ask("mac", first).getJSONArray("items").length())
        val done = ask("mac", page)
        assertEquals(0, done.getJSONArray("items").length())
        assertEquals(page.getLong("last"), done.getLong("last"))
        assertFalse(file.readText().contains("Gone soon"))
    }

    @Test
    fun `it waits for every computer that keeps a history`() {
        val mac = ask("mac")
        ask("pc")
        LinkNotifHistory.store(context, value("a", "For both"))
        ask("mac", ask("mac", mac))
        assertTrue(file.readText().contains("For both"))
        ask("pc", ask("pc"))
        assertFalse(file.readText().contains("For both"))
    }

    @Test
    fun `with the history off, or the computer unpaired, nothing stays`() {
        ask("mac")
        LinkNotifHistory.store(context, value("a", "Private"))
        assertTrue(file.exists())
        LinkNotifHistory.answer(context, "mac", JSONObject().put("off", true))
        assertFalse(file.exists())

        ask("mac")
        LinkNotifHistory.store(context, value("a", "Private"))
        LinkPermissions.forget(context, "mac")
        assertFalse(file.exists())
    }

    @Test
    fun `notifications are passed over only while no computer has asked and no file is left`() {
        assertTrue(LinkNotifHistory.nobodyAsked)
        ask("mac")
        assertFalse(LinkNotifHistory.nobodyAsked)
        LinkNotifHistory.answer(context, "mac", JSONObject().put("off", true))
        assertTrue(LinkNotifHistory.nobodyAsked)

        // One that was being kept as the computer left: the next notification has to erase it.
        LinkNotifHistory.store(context, value("a", "Private"))
        assertTrue(file.exists())
        assertFalse(LinkNotifHistory.nobodyAsked)
    }

    @Test
    fun `a computer whose notifications are off for now still counts as one that asked`() {
        val access = LinkPermissions.accessFor(LinkNotifHistory.REQUEST)!!
        ask("work")
        LinkPermissions.set(context, "work", access, false)
        LinkNotifHistory.forget(context, "other")
        assertFalse(file.exists())
        assertFalse(LinkNotifHistory.nobodyAsked)
        LinkPermissions.forget(context, "work")
        assertTrue(LinkNotifHistory.nobodyAsked)
    }

    @Test
    fun `it goes with the notifications switch of each computer`() {
        val access = LinkPermissions.accessFor(LinkNotifHistory.REQUEST)!!
        assertEquals("notifications", access.key)
        assertTrue(LinkNotifHistory.FEATURE in access.features)
        assertNull(LinkFeatures.usageOf(LinkNotifHistory.REQUEST))
    }
}
