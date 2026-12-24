package com.vkpdeveloper.ftw.actions

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.LauncherApps
import android.content.pm.ResolveInfo
import android.content.pm.ShortcutInfo
import android.provider.ContactsContract
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ActionToolsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val tools = ActionTools(context)

    @Test
    fun `one app that can share opens straight away, never the chooser`() = runBlocking {
        handlesShare("com.google.android.keep", "Keep")
        val done = tools.execute(ActionTools.SHARE_TEXT, share(null)) as ActionResult.Done
        assertEquals("Keep", done.data.getString("app"))
        assertEquals("com.google.android.keep", started()?.component?.packageName)
    }

    @Test
    fun `several apps ask which one, and the pick opens that app`() = runBlocking {
        handlesShare("com.google.android.keep", "Keep")
        handlesShare("com.google.android.gm", "Gmail")
        val choose = tools.execute(ActionTools.SHARE_TEXT, share(null)) as ActionResult.Choose
        assertEquals("Which app should I use, Keep or Gmail?", choose.prompt)
        assertEquals(setOf("Keep", "Gmail"), choose.options.map { it.label }.toSet())
        assertNull(started())
        choose.options.first { it.label == "Gmail" }.run()
        assertEquals("com.google.android.gm", started()?.component?.packageName)
    }

    @Test
    fun `a named app opens with no question, and a wrong name fails without opening anything`() = runBlocking {
        handlesShare("com.google.android.keep", "Keep")
        handlesShare("com.google.android.gm", "Gmail")
        val done = tools.execute(ActionTools.SHARE_TEXT, share("gmail")) as ActionResult.Done
        assertEquals("Gmail", done.data.getString("app"))
        started()
        val error = runCatching { tools.execute(ActionTools.SHARE_TEXT, share("Telegram")) }.exceptionOrNull()
        assertEquals("app_not_found", (error as ToolInputException).code)
        assertNull(started())
    }

    @Test
    fun `chat gets a question back to ask, or the confirmed action run`() = runBlocking {
        var ran = 0
        val single = ActionResult.Choose("WhatsApp to Ana", listOf(ActionResult.Choose.Option("Open WhatsApp") {
            ran++
            ActionResult.Done(JSONObject().put("message", "Opened"))
        }))
        assertEquals("Opened", ActionTools.forChat(single).getString("message"))
        assertEquals(1, ran)
        val several = ActionResult.Choose("Which app?", listOf("Keep", "Gmail").map {
            ActionResult.Choose.Option(it) { error("not picked") }
        })
        val asked = ActionTools.forChat(several)
        assertTrue(asked.getBoolean("needs_choice"))
        assertEquals(2, asked.getJSONArray("options").length())
        // Kiran was not asked for, so the approved message must not go to them unasked.
        val guess = ActionResult.Choose("Do you want me to message Kiran instead?", listOf(ActionResult.Choose.Option("Kiran") { error("not picked") }), guess = true)
        assertTrue(ActionTools.forChat(guess).getBoolean("needs_choice"))
    }

    @Test
    fun `a contact pinned to home is not a shortcut, because opening it can call`() = runBlocking {
        val launcher = shadowOf(context.getSystemService(LauncherApps::class.java))
        launcher.setHasShortcutHostPermission(true)
        shadowOf(context.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI),
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "com.android.contacts"; name = "People" } },
        )
        fun pin(id: String, pkg: String, label: String) {
            val info = ShortcutInfo.Builder(context, id).setShortLabel(label).setIntent(Intent(Intent.ACTION_VIEW)).build()
            ReflectionHelpers.setField(info, "mPackageName", pkg)
            ReflectionHelpers.callInstanceMethod<Unit>(info, "addFlags", ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, FLAG_PINNED))
            launcher.addDynamicShortcut(info)
        }
        pin("1", "com.android.contacts", "Mom")
        pin("2", "com.whatsapp", "Mom group")
        val found = tools.execute(ActionTools.FIND_SHORTCUTS, JSONObject().put("query", "mom").put("app", JSONObject.NULL)) as ActionResult.Done
        val labels = found.data.getJSONArray("shortcuts").let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("label") } }
        assertEquals(listOf("Mom group"), labels)
    }

    @Test
    fun `payment and message links carry the details`() {
        assertEquals(
            "upi://pay?pa=ravi%40okaxis&pn=Ravi&am=250.00&cu=INR",
            AppIntents.upiLink("ravi@okaxis", "Ravi", 250.0, null),
        )
        assertNull(AppIntents.upiLink("ravi", null, null, null))
        assertEquals(
            "https://api.whatsapp.com/send?phone=919876543210&text=Running%20late",
            AppIntents.whatsAppLink("+91 98765 43210", "Running late"),
        )
        assertEquals("mailto:?subject=Lunch", AppIntents.mailto(null, "Lunch", null))
    }

    @Test
    fun `the spend card gets the whole amount, however large`() {
        ShadowSettings.setCanDrawOverlays(true)
        listOf(10_000_000.0, 123_456_789.5, 250.0).forEach { amount ->
            ScreenPullTool(context, tools).spendCard(amount, "flat")
            assertEquals(amount, MoneyLogRepository(context).allPending().last().amount, 0.0)
        }
    }

    @Test
    fun `message tools never advertise sending`() {
        val message = ActionTools.specs.first { it.name == ActionTools.MESSAGE_CONTACT }
        assertFalse(message.definition.getString("description").contains("Sends"))
        assertEquals(ActionTools.names - ActionTools.FIND_SHORTCUTS, ActionTools.opening)
    }

    /** ShortcutInfo.FLAG_PINNED, which only Android itself sets. */
    private val FLAG_PINNED = 1 shl 1

    private fun share(app: String?) = JSONObject().put("text", "Meet at 6").put("app", app ?: JSONObject.NULL)

    private fun started(): Intent? = shadowOf(context).nextStartedActivity

    private fun handlesShare(pkg: String, label: String) {
        val app = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
            enabled = true
        }
        val pm = shadowOf(context.packageManager)
        pm.installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = app
        })
        pm.addResolveInfoForIntent(
            AppIntents.shareText("x"),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = pkg
                    name = "$pkg.Share"
                    applicationInfo = app
                }
            },
        )
    }
}
