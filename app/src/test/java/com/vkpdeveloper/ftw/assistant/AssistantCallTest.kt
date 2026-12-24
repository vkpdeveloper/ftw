package com.vkpdeveloper.ftw.assistant

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.actions.ActionResult
import com.vkpdeveloper.ftw.actions.ActionTools
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilities
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "Call mom", from the words to the phone app: who is asked about, and when a call may start. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AssistantCallTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val said = mutableListOf<String>()
    private var open = true

    @Before
    fun phone() {
        Robolectric.setupContentProvider(Contacts::class.java, "com.android.contacts")
        Contacts.rows = listOf(row(1, "Mom ❤️", "98765 43210"), row(2, "Tom", "91111 11111"))
        shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        val dialer = ComponentName("com.android.dialer", "com.android.dialer.Dialer")
        shadowOf(context.packageManager).apply {
            addActivityIfNotPresent(dialer)
            listOf(Intent.ACTION_CALL, Intent.ACTION_DIAL).forEach { action ->
                addIntentFilterForActivity(dialer, IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("tel") })
            }
        }
    }

    @Test
    fun `yes says the words, then calls`() = runBlocking {
        var startedWhileTalking = false
        val tools = tools(announce = { said += it; startedWhileTalking = started() != null })
        val question = tools.call("mom")
        assertEquals("Do you want me to call Mom?", question.text())
        assertEquals(listOf("Call"), question.labels())
        assertNull(started())
        assertTrue(said.isEmpty())

        val reply = tools.confirm(question.id(0))
        assertEquals("Okay, calling Mom.", reply.text())
        assertEquals(listOf("Okay, calling Mom."), said)
        assertFalse(startedWhileTalking)
        started().let {
            assertEquals(Intent.ACTION_CALL, it?.action)
            assertEquals("tel:9876543210", it?.dataString)
        }
    }

    @Test
    fun `cancelled while it talks means no call`() = runBlocking {
        val talking = CompletableDeferred<Unit>()
        val tools = tools(announce = { talking.complete(Unit); awaitCancellation() })
        val id = tools.call("mom").id(0)
        var reply: JSONObject? = null
        val job = launch { reply = tools.confirm(id) }
        talking.await()
        job.cancelAndJoin()
        // The cancel itself comes through: it is not turned into a reply.
        assertTrue(job.isCancelled)
        assertNull(reply)
        assertNull(started())
    }

    @Test
    fun `the bar closing while it talks means no call`() = runBlocking {
        val tools = tools(announce = { open = false })
        val reply = tools.confirm(tools.call("mom").id(0))
        assertEquals("assistant_closed", reply.code())
        assertNull(started())
    }

    @Test
    fun `a computer can not start a call, whatever it asks for`() = runBlocking {
        val tools = AssistantTools(context, announce = { said += it }, onPhone = false) { true }
        listOf("mom", "Mom ❤️", "Tom", "98765 43210", "112").forEach { query ->
            assertEquals(query, "phone_only", tools.call(query).code())
        }
        assertNull(started())
        assertTrue(said.isEmpty())
    }

    @Test
    fun `no such person is a plain no, and a near name is offered as one`() = runBlocking {
        Contacts.rows = listOf(row(1, "Tom", "91111 11111"), row(2, "Mohan", "92222 22222"), row(3, "Kiran Rao", "93333 33333"))
        val mom = tools().call("mom")
        assertEquals("contact_not_found", mom.code())
        assertEquals("I can't find Mom in your contacts.", mom.error())
        val near = tools().call("karan rau")
        assertEquals("I can't find Karan Rau. Do you want me to call Kiran Rao instead?", near.text())
        // One letter off is how speech spells names, and the question still says whose it is.
        assertEquals("Do you want me to call Kiran Rao?", tools().call("kiran rau").text())
        assertNull(started())
    }

    @Test
    fun `several numbers are one person`() = runBlocking {
        Contacts.rows = listOf(row(1, "Mom", "98765 43210"), row(1, "Mom", "011 2345 6789", Phone.TYPE_WORK))
        assertEquals("Do you want me to call Mom on mobile?", tools().call("mom").text())
        assertEquals("Do you want me to call Mom at work?", tools().call("mom work").text())

        Contacts.rows = listOf(row(1, "Mom", "011 2345 6780", Phone.TYPE_HOME), row(1, "Mom", "011 2345 6789", Phone.TYPE_WORK))
        val tools = tools()
        val which = tools.call("mom")
        assertEquals("Which number should I call for Mom, home or work?", which.text())
        assertEquals(listOf("Home", "Work"), which.labels())
        assertEquals(listOf("\u00B7\u00B76780", "\u00B7\u00B76789"), which.details())
        // Picking the number is the yes.
        assertEquals("Okay, calling Mom.", tools.confirm(which.id(1)).text())
        assertEquals("tel:01123456789", started()?.dataString)
    }

    @Test
    fun `two numbers that differ in the area code are both offered`() = runBlocking {
        Contacts.rows = listOf(
            row(1, "Mom", "+1 302 555 0131") + (Phone.NORMALIZED_NUMBER to "+13025550131"),
            row(1, "Mom", "(202) 555-0131") + (Phone.NORMALIZED_NUMBER to "+12025550131"),
        )
        // Both end in 0131, so only the whole number tells them apart.
        val which = tools().call("mom")
        assertEquals("Which number should I call for Mom, +1 302 555 0131 or (202) 555-0131?", which.text())
        assertEquals(listOf("+1 302 555 0131", "(202) 555-0131"), which.labels())
    }

    @Test
    fun `a number they don't have is said before another one is offered`() = runBlocking {
        Contacts.rows = listOf(row(1, "Rahul Verma", "98765 43210"), row(2, "Rahul Mehta", "91111 11111"), row(3, "Tom", "92222 22222"))
        assertEquals("I don't see a work number for Tom. Do you want me to call the mobile one?", tools().call("tom at work").text())
        assertEquals("I don't see a number ending 9999 for Tom. Do you want me to call the mobile one?", tools().call("tom 9999").text())
        // Also when the name had to be asked about first.
        val tools = tools()
        val second = tools.confirm(tools.call("rahul at work").id(1))
        assertEquals("I don't see a work number for Rahul Mehta. Do you want me to call the mobile one?", second.text())
        assertNull(started())
        assertEquals("Okay, calling Rahul Mehta.", tools.confirm(second.id(0)).text())
    }

    @Test
    fun `an ambulance is called for in the dialer, with or without contacts`() = runBlocking {
        assertEquals("112, the emergency number, is ready in the dialer. Tap Call there.", tools().call("ambulance").text())
        started().let { assertEquals("${Intent.ACTION_DIAL} tel:112", "${it?.action} ${it?.dataString}") }
        shadowOf(context).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertEquals("112, the emergency number, is ready in the dialer. Tap Call there.", tools().call("police").text())
        assertEquals(Intent.ACTION_DIAL, started()?.action)
    }

    @Test
    fun `alarms and timers are said before the clock app takes over`() = runBlocking {
        val clock = ComponentName("com.android.deskclock", "com.android.deskclock.HandleApiCalls")
        shadowOf(context.packageManager).addActivityIfNotPresent(clock)
        var early = false
        val tools = tools(announce = { said += it; early = early || started() != null })
        val reply = tools.execute("start_timer", JSONObject().put("seconds", 300).put("label", JSONObject.NULL))
        assertEquals("Starting a timer for 5 minutes.", reply.text())
        assertEquals(listOf("Starting a timer for 5 minutes."), said)
        assertFalse(early)
        assertEquals(AlarmClock.ACTION_SET_TIMER, started()?.action)
        assertEquals("invalid_argument", tools.execute("start_timer", JSONObject().put("seconds", 0).put("label", JSONObject.NULL)).code())
        assertEquals("nothing is said that won't happen", 1, said.size)
    }

    @Test
    fun `two people are both named in the question`() = runBlocking {
        Contacts.rows = listOf(row(1, "Rahul Sharma", "98765 43210"), row(2, "Rahul Verma", "91111 11111"))
        val tools = tools()
        val which = tools.call("rahul")
        assertEquals("Which Rahul should I call, Rahul Sharma or Rahul Verma?", which.text())
        assertEquals("Okay, calling Rahul Verma.", tools.confirm(which.id(1)).text())
        assertEquals("tel:9111111111", started()?.dataString)
    }

    @Test
    fun `two people with the same name are never asked as Rahul or Rahul`() = runBlocking {
        Contacts.rows = listOf(row(1, "Rahul", "98765 43210"), row(2, "Rahul", "011 2345 6789", Phone.TYPE_WORK))
        val tools = tools()
        val which = tools.call("rahul")
        assertEquals("Which Rahul should I call, Rahul mobile or Rahul work?", which.text())
        assertEquals(listOf("Rahul mobile", "Rahul work"), which.labels())
        assertEquals(listOf("Mobile \u00B7\u00B73210", "Work \u00B7\u00B76789"), which.details())
        assertEquals("Okay, calling Rahul.", tools.confirm(which.id(1)).text())
        assertEquals("tel:01123456789", started()?.dataString)
        // Saying which one is as good as picking it, but still a question.
        assertEquals("Do you want me to call Rahul at work?", tools().call("rahul at work").text())

        Contacts.rows = listOf(row(1, "Rahul \u2764\uFE0F", "98765 43210"), row(2, "Rahul \uD83C\uDFCF", "91111 11111"))
        val emoji = tools().call("rahul")
        assertEquals("Which Rahul should I call, Rahul ending 3210 or Rahul ending 1111?", emoji.text())
        assertEquals(listOf("Rahul \u2764\uFE0F ending 3210", "Rahul \uD83C\uDFCF ending 1111"), emoji.labels())
        assertEquals("Do you want me to call Rahul on mobile?", tools().call("rahul 1111").text())
        assertNull(started())
    }

    @Test
    fun `without phone access it asks for it and offers the dialer`() = runBlocking {
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)
        val tools = tools()
        val question = tools.call("mom")
        assertEquals("I need phone access to call Mom for you. Do you want me to open the dialer instead?", question.text())
        assertEquals(Capability.CALL_PHONE, BlockedCapabilities.from(question)?.capability)
        assertNull(started())
        assertEquals("Mom's number is ready in the dialer. Tap Call there.", tools.confirm(question.id(0)).text())
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        // The dialer waits for a tap, so there is no call to announce.
        assertTrue(said.isEmpty())

        shadowOf(context).grantPermissions(Manifest.permission.CALL_PHONE)
        val after = tools.call("mom")
        assertEquals("Do you want me to call Mom?", after.text())
        assertNull(BlockedCapabilities.from(after))
    }

    @Test
    fun `agreeing to the dialer never becomes a call, also when phone access was turned on since`() = runBlocking {
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)
        val tools = tools()
        val question = tools.call("mom")
        shadowOf(context).grantPermissions(Manifest.permission.CALL_PHONE)
        tools.confirm(question.id(0))
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        assertTrue(said.isEmpty())
    }

    @Test
    fun `emergency numbers go to the phone app and service codes nowhere`() = runBlocking {
        Contacts.rows = listOf(row(1, "Police", "112"), row(2, "Balance", "*121#"))
        val tools = tools()
        assertEquals("112 is ready in the dialer. Tap Call there.", tools.call("112").text())
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        assertEquals("Police's number is ready in the dialer. Tap Call there.", tools.confirm(tools.call("police").id(0)).text())
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        assertEquals("invalid_number", tools.confirm(tools.call("balance").id(0)).code())
        assertEquals("invalid_number", tools.call("*121#").code())
        assertNull(started())
        assertTrue(said.isEmpty())
    }

    @Test
    fun `a contact deleted after the question is not called`() = runBlocking {
        val tools = tools()
        val id = tools.call("mom").id(0)
        Contacts.rows = emptyList()
        assertEquals("contact_changed", tools.confirm(id).code())
        assertNull(started())
        assertTrue(said.isEmpty())
    }

    @Test
    fun `a message for a number that isn't saved is asked about, in chat too`() = runBlocking {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.whatsapp"
            applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp"; enabled = true }
        })
        suspend fun write(to: String) = ActionTools(context).execute(
            ActionTools.MESSAGE_CONTACT,
            JSONObject().put("contact", to).put("text", "Running late").put("app", "WhatsApp"),
        ) as ActionResult.Choose
        val missing = write("tom at work")
        assertEquals("I don't see a work number for Tom. Do you want me to write \"Running late\" to Tom on mobile in WhatsApp?", missing.prompt)
        assertTrue(ActionTools.forChat(missing).getBoolean("needs_choice"))
        assertNull(started())

        val saved = write("tom")
        assertEquals("Do you want me to write \"Running late\" to Tom in WhatsApp?", saved.prompt)
        assertFalse(saved.guess)
    }

    private fun tools(announce: suspend (String) -> Unit = { said += it }) = AssistantTools(context, announce) { open }

    private suspend fun AssistantTools.call(query: String) = execute("call_contact", JSONObject().put("query", query))

    private fun JSONObject.text() = optJSONObject("data")?.optString("message") ?: "failed: $this"

    private fun JSONObject.error(): String = getJSONObject("error").getString("message")

    private fun JSONObject.code() = optJSONObject("error")?.optString("code") ?: "worked: $this"

    private fun JSONObject.choices() = getJSONObject("data").getJSONArray("choices")

    private fun JSONObject.id(index: Int): String = choices().getJSONObject(index).getString("id")

    private fun JSONObject.labels() = choices().let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("label") } }

    private fun JSONObject.details() = choices().let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("detail") } }

    private fun started(): Intent? = shadowOf(context).nextStartedActivity

    private fun row(id: Long, name: String, number: String, type: Int = Phone.TYPE_MOBILE) =
        mapOf(Phone.CONTACT_ID to id, Phone.DISPLAY_NAME to name, Phone.NUMBER to number, Phone.TYPE to type)

    class Contacts : ContentProvider() {
        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply { rows.forEach { row -> addRow(columns.map { row[it] }) } }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        companion object {
            var rows = emptyList<Map<String, Any>>()
        }
    }
}
